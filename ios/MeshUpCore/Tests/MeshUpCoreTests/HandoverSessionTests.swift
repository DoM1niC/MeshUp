import Foundation
import XCTest
@testable import MeshUpCore

/// Hauptgerät übertragen über eine Verbindung im Speicher (HandoverSessionTest der App), mit echter Ablage beider Seiten
/// ([HandoverStore] samt Schlüsselbund) und echten Gerätelisten: Erfolg, Ablehnung, nicht direkt verbunden, falscher Schlüssel –
/// und ein Abbruch in jedem Schritt, danach das Klären beim nächsten Verbinden. Nach jedem Fall gibt es genau ein Hauptgerät.
final class HandoverSessionTests: XCTestCase {
    private let account = KeyPair.generate()
    private var accountId: String { account.publicKey.hex }
    private let n = KeyPair.generate()
    private var nId: String { n.publicKey.hex }
    /// Kurz, aber nicht zu knapp: unter starker Last (volle Suite neben Builds) liefen die knapperen Grenzen ab.
    private let fast = PairTimeouts(info: 5, confirm: 8, finish: 4)
    private var main: Messenger!
    private var tablet: Messenger!
    private var old: OldSide!
    private var new: NewSide!
    private var dirs = [URL]()

    override func setUp() async throws {
        main = try Messenger(identity: account, mailboxSecret: Crypto.randomBytes(32), configuration: MessengerConfiguration(databasePath: nil, nodes: []))
        tablet = try Messenger(identity: n, account: accountId, mailboxSecret: Crypto.randomBytes(32),
                               configuration: MessengerConfiguration(databasePath: nil, nodes: []))
        // Gekoppelt: das Tablet als Zweitgerät.
        await main.ensureOwnList()
        let proof = try DeviceListBody.proof(deviceKeys: n, account: account.publicKey)
        let added = await main.addOwnDevice(key: n.publicKey, kind: DeviceListBody.tablet, proof: proof)
        await tablet.adoptOwnList(try XCTUnwrap(added))
        old = OldSide(files: HandoverStore(dataDirectory: try tempDir(), secrets: MemorySecretStore()), main: main, account: account, target: nId)
        new = NewSide(files: HandoverStore(dataDirectory: try tempDir(), secrets: MemorySecretStore()), tablet: tablet, account: accountId, device: nId)
    }

    override func tearDown() {
        for d in dirs { try? FileManager.default.removeItem(at: d) }
        super.tearDown()
    }

    private func tempDir() throws -> URL {
        let d = FileManager.default.temporaryDirectory.appendingPathComponent("handover-\(UUID().uuidString)", isDirectory: true)
        try FileManager.default.createDirectory(at: d, withIntermediateDirectories: true)
        dirs.append(d)
        return d
    }

    /// Bisheriges Hauptgerät: Ablage wie in Messenger+Handover.swift.
    final class OldSide: @unchecked Sendable {
        let id = Crypto.randomBytes(Handover.idSize)
        let files: HandoverStore
        let main: Messenger
        let account: KeyPair
        let target: String
        private let lock = NSLock()
        private var _fresh: KeyPair?
        var fresh: KeyPair? { lock.withLock { _fresh } }

        init(files: HandoverStore, main: Messenger, account: KeyPair, target: String) {
            self.files = files
            self.main = main
            self.account = account
            self.target = target
        }

        func hooks() -> HandoverPrimary.Hooks {
            HandoverPrimary.Hooks(
                prepare: { [self] in
                    let k = KeyPair.generate()
                    lock.withLock { _fresh = k }
                    let proof = try DeviceListBody.proof(deviceKeys: k, account: account.publicKey)
                    guard let list = await main.transferList(target: target, newKey: k.publicKey, newProof: proof) else {
                        throw PairFailure(PairProtocol.Reason.failed)
                    }
                    try files.saveFreshKey(k.privateKey)
                    try files.saveOutgoing(.init(id: id.hex, account: account.publicKey.hex, target: target, targetName: "Tablet", phase: .pending,
                                                 listBody: list.body.hex, listSig: list.sig.hex, version: list.version, newKey: k.publicKey.hex, at: 1))
                    return .init(listBody: list.body, listSig: list.sig, accountPrivateKey: account.privateKey, extra: nil, push: "push-h")
                },
                commit: { [self] push in
                    guard var o = files.outgoing() else { return }
                    o.phase = .committed
                    o.push = push
                    try? files.saveOutgoing(o)
                },
                abort: { [self] forget in
                    guard var o = files.outgoing() else { return }
                    if forget {
                        files.dropOutgoing()
                    } else {
                        o.phase = .aborted
                        try? files.saveOutgoing(o)
                    }
                }
            )
        }
    }

    /// Zielgerät: Rückfrage, Ablage der Kopie.
    final class NewSide: @unchecked Sendable {
        let files: HandoverStore
        let tablet: Messenger
        let account: String
        let device: String
        var confirm = true
        var confirmDelay: TimeInterval = 0
        var stageDelay: TimeInterval = 0

        init(files: HandoverStore, tablet: Messenger, account: String, device: String) {
            self.files = files
            self.tablet = tablet
            self.account = account
            self.device = device
        }

        func hooks(_ id: Data) -> HandoverTarget.Hooks {
            HandoverTarget.Hooks(
                confirm: { [self] in
                    if confirmDelay > 0 { try? await Task.sleep(nanoseconds: UInt64(confirmDelay * 1_000_000_000)) }
                    return confirm
                },
                ownVersion: { [self] in await tablet.ownListVersion },
                stage: { [self] key, list, newKey, extra, push in
                    if stageDelay > 0 { try? await Task.sleep(nanoseconds: UInt64(stageDelay * 1_000_000_000)) }
                    try? files.saveAccountKey(key.privateKey)
                    try? files.saveIncoming(.init(id: id.hex, from: account, fromName: "Pixel", newKey: newKey, previous: device, listBody: list.body.hex,
                                                  listSig: list.sig.hex, version: list.version, extra: extra, push: push, at: 1))
                    return nil
                },
                push: { "push-n" },
                commit: { [self] in
                    guard var i = files.incoming() else { return }
                    i.committed = true
                    try? files.saveIncoming(i)
                },
                discard: { [self] in files.dropIncoming() }
            )
        }
    }

    /// Wie auf der Leitung: kodiert und wieder gelesen.
    private static func wire(_ m: PairMessage) -> PairMessage { PairProtocol.decode(PairProtocol.encode(m))! }

    /// Verbindung im Speicher: Bei einem Nachrichtentyp [cutOn] reißt sie ab (die Nachricht geht verloren).
    final class Wire: @unchecked Sendable {
        let cutOn: Int
        let direct: Bool
        let tamperKey: Bool
        let accountId: String
        let nId: String
        private let lock = NSLock()
        private var down = false
        private var _sent = [Int]()
        var old: HandoverPrimary!
        var new: HandoverTarget!

        init(cutOn: Int = -1, direct: Bool = true, tamperKey: Bool = false, accountId: String, nId: String) {
            self.cutOn = cutOn
            self.direct = direct
            self.tamperKey = tamperKey
            self.accountId = accountId
            self.nId = nId
        }

        var sent: [Int] { lock.withLock { _sent } }

        /// false = Verbindung weg; true und [cut] = sie riss eben ab.
        fileprivate func pass(_ t: Int) -> (ok: Bool, cut: Bool) {
            lock.withLock {
                if down { return (false, false) }
                _sent.append(t)
                if t == cutOn {
                    down = true
                    return (true, true)
                }
                return (true, false)
            }
        }

        fileprivate func cut() {
            old.deliver(.down(peer: nId))
            new.deliver(.down(peer: accountId))
        }

        var toNew: PairLink { End(wire: self, toNew: true) }
        var toOld: PairLink { End(wire: self, toNew: false) }

        struct End: PairLink {
            let wire: Wire
            let toNew: Bool

            func send(_ message: PairMessage) async -> Bool {
                let (ok, cut) = wire.pass(message.t)
                guard ok else { return false }
                if cut {
                    wire.cut()
                    return true
                }
                if toNew {
                    // Das Angebot nimmt in der App der Messenger an und startet damit das Ziel – hier läuft es schon.
                    if message.t == Handover.Kind.offer { return true }
                    var m = message
                    if wire.tamperKey, m.t == Handover.Kind.key { m.key = KeyPair.generate().privateKey }
                    wire.new.deliver(.message(peer: wire.accountId, HandoverSessionTests.wire(m)))
                } else {
                    wire.old.deliver(.message(peer: wire.nId, HandoverSessionTests.wire(message)))
                }
                return true
            }

            func sendData(offset: Int64, bytes: Data) async -> Bool { false }

            func isDirect() async -> Bool { wire.direct }
        }
    }

    private func makeWire(cutOn: Int = -1, direct: Bool = true, tamperKey: Bool = false) -> Wire {
        Wire(cutOn: cutOn, direct: direct, tamperKey: tamperKey, accountId: accountId, nId: nId)
    }

    /// Beide Seiten bis zum Ende; [onRunning] läuft nebenher (etwa „Abbrechen“ drücken).
    private func go(_ w: Wire? = nil, onRunning: (@Sendable (HandoverPrimary, Wire) async -> Void)? = nil) async throws
        -> (HandoverPrimary.State, HandoverTarget.State) {
        let w = w ?? makeWire()
        let stored = await main.ownList()
        let current = try XCTUnwrap(stored)
        w.old = HandoverPrimary(id: old.id, peer: nId, link: w.toNew, currentBody: current.body, currentSig: current.sig, accountName: "Anna",
                                hooks: old.hooks(), timeouts: fast)
        w.new = HandoverTarget(id: old.id, peer: accountId, account: accountId, device: nId, offered: current, link: w.toOld,
                               hooks: new.hooks(old.id), timeouts: fast)
        let oldSession = w.old!
        let newSession = w.new!
        async let target = newSession.run()
        async let primary = oldSession.run()
        let side = Task { await onRunning?(oldSession, w) }
        let result = await (primary, target)
        side.cancel()
        return result
    }

    /// Wer nach dem nächsten Start Hauptgerät ist: das bisherige, bis es COMMITTED hält; das Ziel, sobald es abgeschlossen hat.
    private func primaries() -> [String] {
        (old.files.outgoing()?.phase != .committed ? ["alt"] : []) + (new.files.incoming()?.committed == true ? ["neu"] : [])
    }

    /// Wer den Kontoschlüssel hält (auch als noch nicht bestätigte Kopie) – nie niemand.
    private func holders() -> [String] {
        (old.files.outgoing()?.phase != .committed ? ["alt"] : []) + (new.files.incoming() != nil ? ["neu"] : [])
    }

    /// Neu verbunden, wie in Messenger+Handover.swift: Das bisherige Hauptgerät fragt (PENDING), bricht ab (ABORTED) oder meldet
    /// DONE; das Ziel fragt mit seiner Kopie. Antworten laufen, bis nichts mehr hin und her geht. true = Kopie verloren.
    private func settle() -> Bool {
        var lost = false
        var queue = [(toNew: Bool, m: PairMessage)]()
        if let o = old.files.outgoing() {
            let t: Int
            switch o.phase {
            case .pending: t = Handover.Kind.query
            case .aborted: t = Handover.Kind.abort
            case .committed: t = Handover.Kind.done
            }
            queue.append((true, PairMessage(t, sid: Data(hex: o.id))))
        }
        if let i = new.files.incoming(), !i.committed { queue.append((false, PairMessage(Handover.Kind.query, sid: Data(hex: i.id)))) }
        var rounds = 0
        while !queue.isEmpty {
            rounds += 1
            XCTAssertLessThan(rounds, 20, "Klären hört nicht auf")
            if rounds >= 20 { break }
            let (toNew, m) = queue.removeFirst()
            let sid = m.sid!
            if toNew {
                let i = new.files.incoming()
                switch Handover.newReply(staged: i != nil && i?.committed == false, matches: i?.id == sid.hex, type: m.t) {
                case .commit:
                    var c = i!
                    c.committed = true
                    try? new.files.saveIncoming(c)
                case .discardAndAbort:
                    new.files.dropIncoming()
                    queue.append((false, PairMessage(Handover.Kind.abort, sid: sid)))
                case .staged:
                    var s = PairMessage(Handover.Kind.staged, sid: sid)
                    s.push = "push-n"
                    queue.append((false, s))
                case .abort:
                    queue.append((false, PairMessage(Handover.Kind.abort, sid: sid)))
                default:
                    break
                }
            } else {
                let o = old.files.outgoing()
                switch Handover.oldReply(o?.phase, matches: o?.id == sid.hex, type: m.t) {
                case .commitAndDone:
                    var c = o!
                    c.phase = .committed
                    c.push = m.push
                    try? old.files.saveOutgoing(c)
                    queue.append((true, PairMessage(Handover.Kind.done, sid: sid)))
                case .done:
                    queue.append((true, PairMessage(Handover.Kind.done, sid: sid)))
                case .abort:
                    queue.append((true, PairMessage(Handover.Kind.abort, sid: sid)))
                case .forget:
                    old.files.dropOutgoing()
                case .lost:
                    lost = true
                default:
                    break
                }
            }
        }
        return lost
    }

    func testHandingOverMakesTheTargetPrimaryAndTheOldOneASecondary() async throws {
        let (p, t) = try await go()
        XCTAssertEqual(p, .done(confirmed: true))
        XCTAssertEqual(t, .done)
        XCTAssertEqual(primaries(), ["neu"])
        let o = try XCTUnwrap(old.files.outgoing())
        XCTAssertEqual(o.push, "push-n")
        XCTAssertEqual(new.files.incoming()?.push, "push-h")
        // Beim nächsten Start: Das Ziel wird Hauptgerät mit A …
        XCTAssertTrue(new.files.applyIdentity())
        let nIdentities = IdentityStore(secrets: new.files.secrets)
        XCTAssertEqual(try nIdentities.load(), account)
        XCTAssertNil(try nIdentities.loadSecondary())
        // … das bisherige Zweitgerät mit dem frischen Schlüssel, ohne A.
        XCTAssertTrue(old.files.applyIdentity())
        let hIdentities = IdentityStore(secrets: old.files.secrets)
        let secondary = try XCTUnwrap(try hIdentities.loadSecondary())
        XCTAssertEqual(secondary.account, accountId)
        XCTAssertEqual(secondary.device, old.fresh)
        XCTAssertNil(try hIdentities.load())
        XCTAssertNil(old.files.freshKey(), "frischer Schlüssel liegt nur noch als Geräteschlüssel im Schlüsselbund")
        // Ein zweiter Start wechselt nichts mehr.
        XCTAssertFalse(new.files.applyIdentity())
        XCTAssertFalse(old.files.applyIdentity())
        // Die neue Liste: A als Tablet, das bisherige Hauptgerät mit frischem Schlüssel, das alte Tablet widerrufen.
        guard case .success(let list) = DeviceListRules.check(account: accountId, body: Data(hex: o.listBody)!, sig: Data(hex: o.listSig)!) else {
            return XCTFail("Liste ungültig")
        }
        XCTAssertEqual(list.version, 3)
        XCTAssertEqual(list.devices.first(where: \.primary)?.kind, DeviceListBody.tablet)
        XCTAssertTrue(list.revoked.contains(nId))
        XCTAssertTrue(Handover.confirmsTransfer(list, newKey: o.newKey, target: nId))
    }

    func testDeclinedOnTheTargetNothingChanges() async throws {
        new.confirm = false
        let (p, t) = try await go()
        XCTAssertEqual(p, .failed(reason: PairProtocol.Reason.declined, fromPeer: true))
        guard case .failed = t else { return XCTFail("\(t)") }
        XCTAssertNil(old.files.outgoing())
        XCTAssertNil(new.files.incoming())
        XCTAssertEqual(primaries(), ["alt"])
    }

    func testOnlyOverADirectConnection() async throws {
        let w = makeWire(direct: false)
        let wired = w
        let (p, _) = try await go(w) { _, _ in
            // Ohne Angebot wartet das Ziel vergeblich: von außen beenden.
            try? await Task.sleep(nanoseconds: 200_000_000)
            wired.new.cancel()
        }
        XCTAssertEqual(p, .failed(reason: PairProtocol.Reason.relayOnly, fromPeer: false))
        XCTAssertFalse(w.sent.contains(Handover.Kind.key))
        XCTAssertNil(old.files.outgoing())
        XCTAssertEqual(primaries(), ["alt"])
    }

    func testAWrongKeyIsRefusedAndTheOldPrimaryStays() async throws {
        let (p, t) = try await go(makeWire(tamperKey: true))
        XCTAssertEqual(p, .failed(reason: PairProtocol.Reason.badList, fromPeer: true))
        XCTAssertEqual(t, .failed(reason: PairProtocol.Reason.badList, fromPeer: false))
        XCTAssertNil(old.files.outgoing())
        XCTAssertNil(new.files.incoming())
        XCTAssertNil(new.files.accountKey())
        XCTAssertEqual(primaries(), ["alt"])
    }

    func testCancelledWhileOfferingNothingChanges() async throws {
        // Die Rückfrage am Ziel ist noch offen – am Hauptgerät „Abbrechen“.
        new.confirmDelay = 0.5
        let (p, t) = try await go { primary, _ in
            try? await Task.sleep(nanoseconds: 100_000_000)
            primary.cancel(keep: false)
        }
        XCTAssertEqual(p, .failed(reason: PairProtocol.Reason.cancelled, fromPeer: false))
        XCTAssertEqual(t, .failed(reason: PairProtocol.Reason.cancelled, fromPeer: true))
        XCTAssertNil(old.files.outgoing())
        XCTAssertNil(new.files.incoming())
        XCTAssertEqual(primaries(), ["alt"])
    }

    func testConnectionLostBeforeTheKeyNothingChanges() async throws {
        let (p, _) = try await go(makeWire(cutOn: Handover.Kind.accept))
        XCTAssertEqual(p, .failed(reason: PairProtocol.Reason.disconnected, fromPeer: false))
        XCTAssertNil(old.files.outgoing())
        XCTAssertEqual(primaries(), ["alt"])
    }

    func testKeyLostOnTheWaySettlesWithTheOldPrimary() async throws {
        let (p, t) = try await go(makeWire(cutOn: Handover.Kind.key))
        XCTAssertEqual(p, .unresolved(reason: PairProtocol.Reason.disconnected))
        guard case .failed = t else { return XCTFail("\(t)") }
        // Noch offen: Das bisherige Hauptgerät bleibt es, bis geklärt ist.
        XCTAssertEqual(old.files.outgoing()?.phase, .pending)
        XCTAssertEqual(primaries(), ["alt"])
        XCTAssertFalse(settle())
        XCTAssertNil(old.files.outgoing())
        XCTAssertNil(new.files.incoming())
        XCTAssertEqual(primaries(), ["alt"])
    }

    func testConfirmationLostSettlesWithTheTarget() async throws {
        let (p, t) = try await go(makeWire(cutOn: Handover.Kind.staged))
        XCTAssertEqual(p, .unresolved(reason: PairProtocol.Reason.disconnected))
        XCTAssertEqual(t, .unresolved)
        // Beide halten fest: alt PENDING (noch Hauptgerät), neu STAGED (noch nicht) – weiterhin genau eins.
        XCTAssertEqual(primaries(), ["alt"])
        XCTAssertEqual(holders(), ["alt", "neu"])
        XCTAssertFalse(settle())
        XCTAssertEqual(old.files.outgoing()?.phase, .committed)
        XCTAssertEqual(primaries(), ["neu"])
    }

    func testDoneLostSettlesWithTheTarget() async throws {
        let (p, t) = try await go(makeWire(cutOn: Handover.Kind.done))
        guard case .done = p else { return XCTFail("\(p)") }
        XCTAssertEqual(t, .unresolved)
        // Das bisherige ist schon Zweitgerät, das Ziel hält die Kopie und wird es beim nächsten Verbinden (DONE) – nie zwei, und
        // A ist nie weg.
        XCTAssertEqual(primaries(), [])
        XCTAssertEqual(holders(), ["neu"])
        XCTAssertFalse(settle())
        XCTAssertEqual(primaries(), ["neu"])
    }

    func testCancelledAfterTheKeyWentOutTheTargetDiscardsItsCopy() async throws {
        new.stageDelay = 0.6
        let files = old.files
        let (p, _) = try await go { primary, _ in
            // Warten, bis der Schlüssel unterwegs ist (PENDING festgehalten), dann „Abbrechen“.
            while files.outgoing() == nil { try? await Task.sleep(nanoseconds: 10_000_000) }
            primary.cancel(keep: false)
        }
        XCTAssertEqual(p, .failed(reason: PairProtocol.Reason.cancelled, fromPeer: false))
        XCTAssertEqual(primaries(), ["alt"])
        // Was auch immer noch unterwegs war: Klären lässt das Ziel verwerfen, das bisherige bleibt Hauptgerät.
        XCTAssertFalse(settle())
        XCTAssertNil(new.files.incoming())
        XCTAssertNil(old.files.outgoing())
        XCTAssertEqual(primaries(), ["alt"])
    }

    func testAStaleQueryNeverMakesTheTargetPrimary() {
        // Kein Stand am bisherigen Hauptgerät (etwa nach „vergessen“): Eine Rückfrage des Ziels bekommt ABORT.
        try? new.files.saveIncoming(.init(id: String(repeating: "00", count: 16), from: accountId, newKey: String(repeating: "11", count: 32),
                                          previous: nId, listBody: "00", listSig: "00", version: 9, at: 1))
        XCTAssertFalse(settle())
        XCTAssertNil(new.files.incoming())
        XCTAssertEqual(primaries(), ["alt"])
    }

    /// Ablage wie HandoverStoreTest der App: festgehaltene Rollenwechsel in der richtigen Reihenfolge, jeder Schritt wiederholbar,
    /// fremde bzw. fehlende Schlüssel wechseln nichts.
    func testStoreSwitchesRolesOnlyWithMatchingKeys() throws {
        let secrets = MemorySecretStore()
        let files = HandoverStore(dataDirectory: try tempDir(), secrets: secrets)
        let identities = IdentityStore(secrets: secrets)
        try identities.saveSecondary(device: n, account: account.publicKey)
        // Übernahme ohne Schlüssel im Schlüsselbund: nichts.
        try files.saveTakeover(.init(account: accountId, previous: nId, at: 1))
        XCTAssertFalse(files.applyIdentity())
        // Fremder Schlüssel: nichts.
        try files.saveAccountKey(KeyPair.generate().privateKey)
        XCTAssertFalse(files.applyIdentity())
        XCTAssertNotNil(try identities.loadSecondary())
        // Der richtige: Hauptgerät mit A, Geräteschlüssel und Postfach-Geheimnis weg.
        try secrets.write(IdentityStore.mailboxSecretName, Crypto.randomBytes(32))
        try files.saveAccountKey(account.privateKey)
        XCTAssertTrue(files.applyIdentity())
        XCTAssertEqual(try identities.load(), account)
        XCTAssertNil(try identities.loadSecondary())
        XCTAssertNil(try secrets.read(IdentityStore.mailboxSecretName))
        XCTAssertEqual(files.takeover()?.switched, true)
        XCTAssertFalse(files.applyIdentity())
        // Aufräumen: Mit dem letzten Stand fällt die Kopie des Kontoschlüssels.
        files.dropTakeover()
        XCTAssertNil(files.accountKey())
        // Zurücksetzen vergisst beide Schlüssel.
        try files.saveFreshKey(KeyPair.generate().privateKey)
        HandoverStore.forgetKeys(secrets: secrets)
        XCTAssertNil(files.freshKey())
    }
}
