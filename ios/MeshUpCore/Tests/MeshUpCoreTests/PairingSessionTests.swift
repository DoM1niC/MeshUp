import Foundation
import XCTest
@testable import MeshUpCore

/// Kopplungsprotokoll (PairingSessionTest der App): Hauptgerät und neues Gerät über eine Verbindung im Speicher, mit echter
/// Ablage des Teilstands ([PairingStore]) und den Listen eines echten Kerns – Erfolg, Rückfragen, Obergrenze, Widerruf, falsches
/// Geheimnis, Lücken im Datenstrom, manipulierte Liste, Auswahl, nur über den Mesh-Node, Abbruch und Fortsetzen, Abbrechen und
/// Unterbrechen.
final class PairingSessionTests: XCTestCase {
    private var dirs: [URL] = []
    private var account: KeyPair!
    private var core: Messenger!
    private let device = KeyPair.generate()
    private let secret = Crypto.randomBytes(16)
    private var code: PairCode { PairCode(device: device.publicKey, secret: secret, addresses: [], name: "Handy B") }
    /// Kurz, aber nicht zu knapp: Unter starker Last (volle Suite neben Builds) reichte 1 s für INFO nicht – das Hauptgerät gab
    /// auf, und das neue Gerät wartete wie gewollt auf ein neues HELLO.
    private let fast = PairTimeouts(info: 4, confirm: 6, stall: 6, resend: 1, stage: 6, finish: 3, direct: 0.6)
    /// Größe der Kopplungsdatei im Test: drei Blöcke (1 MiB, 1 MiB, Rest).
    private let size = 2 * PairProtocol.minBlock + 300_000

    override func setUp() async throws {
        account = KeyPair.generate()
        core = try Messenger(identity: account, mailboxSecret: Crypto.randomBytes(32), configuration: MessengerConfiguration(databasePath: nil, nodes: []))
        await core.ensureOwnList()
    }

    override func tearDown() {
        for d in dirs { try? FileManager.default.removeItem(at: d) }
        super.tearDown()
    }

    private func tempDir() -> URL {
        let d = FileManager.default.temporaryDirectory.appendingPathComponent("pair-session-\(UUID().uuidString)", isDirectory: true)
        dirs.append(d)
        return d
    }

    private var ownVersion: Int64 { get async { await core.ownListVersion } }

    /// Hauptgerät: Auswahl, gebaute und aufgehobene Dateien.
    final class PrimarySide: PairingPrimaryHooks, @unchecked Sendable {
        let store: PairingStore
        let core: Messenger
        let code: PairCode
        let size: Int
        let lock = NSLock()
        var answer: PairContent? = .previews
        var requests: [PairRequest] = []
        var prepared: [PairContent] = []
        var releases: [Bool] = []
        var data = Data()

        init(store: PairingStore, core: Messenger, code: PairCode, size: Int) {
            self.store = store
            self.core = core
            self.code = code
            self.size = size
        }

        func precheck(kind: Int, proof: Data, app: String) async -> Int? { await core.pairRefusal(key: code.deviceKey, kind: kind, proof: proof) }

        func stored() async -> PairFile? {
            guard let meta = store.outgoing(), meta.device == code.deviceKey else { return nil }
            return try? store.archive(meta)
        }

        func estimate() async -> PairSizes { PairSizes(previews: 300_000, full: Int64(size)) }

        func confirm(name: String, kind: Int, request: PairRequest) async -> PairContent? {
            lock.withLock {
                requests.append(request)
                return answer
            }
        }

        func prepare(content: PairContent) async throws -> PairFile {
            store.dropOutgoing()
            let bytes = Crypto.randomBytes(size)
            try FileManager.default.createDirectory(at: store.dir, withIntermediateDirectories: true)
            try bytes.write(to: store.outFile)
            let meta = PairingStore.Outgoing(device: code.deviceKey, account: core.myKey, snapshot: Crypto.randomBytes(PairProtocol.snapshotSize).hex,
                                             createdAt: Store.now(), content: content.wire, size: Int64(size), savedAt: Store.now())
            try store.saveOutgoing(meta)
            lock.withLock {
                prepared.append(content)
                data = bytes
            }
            return try store.archive(meta)
        }

        func sign(kind: Int, proof: Data) async -> Result<VerifiedDeviceList, PairFailure> {
            if let refused = await core.pairRefusal(key: code.deviceKey, kind: kind, proof: proof) { return .failure(PairFailure(refused)) }
            guard let list = await core.addOwnDevice(key: code.device, kind: kind, proof: proof) else { return .failure(PairFailure(PairProtocol.Reason.failed)) }
            return .success(list)
        }

        func release(_ file: PairFile, keep: Bool) {
            file.archive.close()
            lock.withLock { releases.append(keep) }
            if !keep { store.dropOutgoing() }
        }

        func progress(sent: Int64, total: Int64) {}
    }

    /// Neues Gerät: Rückfragen, Teilstand in der Ablage, was es am Ende vorbereiten würde.
    final class SecondarySide: PairingSecondaryHooks, @unchecked Sendable {
        let store: PairingStore
        let lock = NSLock()
        var confirmAnswer = true
        var shownAccount = ""
        var offers: [PairOffer] = []
        var staged: Data?
        var finalized: VerifiedDeviceList?
        var discarded = 0

        init(store: PairingStore) {
            self.store = store
        }

        func partial(account: String, primary: String) -> PairPartial? { store.partial(account: account, primary: primary) }

        func confirm(accountName: String, account: String, offer: PairOffer) async -> Bool {
            lock.withLock {
                shownAccount = accountName
                offers.append(offer)
                return confirmAnswer
            }
        }

        func checkSpace(size: Int64) -> Int? { nil }

        func openSink(account: String, primary: String, accountName: String, offer: PairOffer) throws -> PairSink {
            try store.openSink(account: account, primary: primary, accountName: accountName, offer: offer)
        }

        func stage(account: String, primary: String) async -> Int? {
            let bytes = try? Data(contentsOf: store.inFile)
            lock.withLock { staged = bytes }
            return nil
        }

        func finalize(list: VerifiedDeviceList) async -> Int? {
            lock.withLock { finalized = list }
            store.dropIncoming()
            return nil
        }

        func discard(keep: Bool) {
            if !keep {
                lock.withLock { discarded += 1 }
                store.dropIncoming()
            }
        }

        func progress(received: Int64, total: Int64) {}
    }

    /// Eine Verbindung im Speicher, mit Störungen.
    final class Wire: @unchecked Sendable {
        let accountId: String
        let deviceId: String
        let lock = NSLock()
        var primary: PairingPrimary!
        var secondary: PairingSecondary!
        var direct = true
        var cutAfter = -1
        var dropData: @Sendable (Int64) -> Bool = { _ in false }
        var tamperList: (Data, Data)?
        var onChunk: @Sendable (Int) -> Void = { _ in }
        var offsets: [Int64] = []
        private var dropped = Set<Int64>()
        private var chunks = 0
        private var down = false

        init(accountId: String, deviceId: String) {
            self.accountId = accountId
            self.deviceId = deviceId
        }

        struct ToSecondary: PairLink {
            let wire: Wire
            func send(_ message: PairMessage) async -> Bool {
                guard !wire.lock.withLock({ wire.down }) else { return false }
                var m = message
                if m.t == PairProtocol.Kind.list, let (body, sig) = wire.tamperList {
                    m.listBody = body
                    m.listSig = sig
                }
                wire.secondary.deliver(.message(peer: wire.accountId, m))
                return true
            }

            func sendData(offset: Int64, bytes: Data) async -> Bool {
                let w = wire
                let (cut, n, drop) = w.lock.withLock { () -> (Bool, Int, Bool) in
                    if w.down { return (true, 0, false) }
                    w.chunks += 1
                    if w.cutAfter >= 0, w.chunks > w.cutAfter {
                        w.down = true
                        return (true, w.chunks, false)
                    }
                    w.offsets.append(offset)
                    return (false, w.chunks, w.dropData(offset) && w.dropped.insert(offset).inserted)
                }
                if cut {
                    if n > 0 {
                        w.primary.deliver(.down(peer: w.deviceId))
                        w.secondary.deliver(.down(peer: w.accountId))
                    }
                    return n > 0
                }
                w.onChunk(n)
                if drop { return true }
                w.secondary.deliver(.data(peer: w.accountId, offset: offset, bytes: bytes))
                return true
            }

            func isDirect() async -> Bool { wire.lock.withLock { wire.direct } }
        }

        struct ToPrimary: PairLink {
            let wire: Wire
            func send(_ message: PairMessage) async -> Bool {
                guard !wire.lock.withLock({ wire.down }) else { return false }
                wire.primary.deliver(.message(peer: wire.deviceId, message))
                return true
            }

            func sendData(offset: Int64, bytes: Data) async -> Bool { false }
            func isDirect() async -> Bool { true }
        }
    }

    /// Ein neues Gerät mit seiner Ablage; Hauptgeräte verbinden sich nacheinander über neue Leitungen.
    final class Pairing: @unchecked Sendable {
        let primarySide: PrimarySide
        let secondarySide: SecondarySide
        let lock = NSLock()
        private var _wire: Wire
        var secondary: PairingSecondary!
        let test: PairingSessionTests

        var wire: Wire { lock.withLock { _wire } }

        init(_ test: PairingSessionTests, primarySide: PrimarySide? = nil, secondarySide: SecondarySide? = nil) {
            self.test = test
            self.primarySide = primarySide ?? test.primarySide()
            self.secondarySide = secondarySide ?? SecondarySide(store: PairingStore(dir: test.tempDir()))
            _wire = Wire(accountId: test.account.publicKey.hex, deviceId: test.device.publicKey.hex)
            secondary = PairingSecondary(code: test.code, device: test.device, linkTo: { [unowned self] _ in Wire.ToPrimary(wire: self.wire) },
                                         hooks: self.secondarySide, timeouts: test.fast)
        }

        func newWire() -> Wire { Wire(accountId: test.account.publicKey.hex, deviceId: test.device.publicKey.hex) }

        func primary(_ w: Wire, primarySecret: Data? = nil) async -> PairingPrimary {
            var c = test.code
            if let primarySecret { c.secret = primarySecret }
            let list = await test.core.ownList()!
            let p = PairingPrimary(code: c, link: Wire.ToSecondary(wire: w), account: test.account.publicKey, primary: test.account.publicKey,
                                   accountName: "Anna", currentList: (list.body, list.sig), hooks: primarySide, timeouts: test.fast)
            w.primary = p
            w.secondary = secondary
            lock.withLock { _wire = w }
            return p
        }

        /// Beide Seiten gleichzeitig bis zum Ende.
        func go(_ w: Wire? = nil) async -> (PairPrimaryState, PairSecondaryState) {
            let p = await primary(w ?? newWire())
            let s = secondary!
            async let second = s.run()
            let first = await p.run()
            // Ist das Hauptgerät fertig, folgt das neue Gerät gleich. Sieht es dessen Ende aber als fortsetzbare Unterbrechung
            // (etwa ein Zeitlimit), wartet es wie gewollt auf ein neues HELLO – der Wächter bricht es dann ab, statt den Test
            // hängen zu lassen.
            let watchdog = Task {
                try? await Task.sleep(nanoseconds: 20_000_000_000)
                if !Task.isCancelled { s.cancel() }
            }
            let result = await second
            watchdog.cancel()
            return (first, result)
        }
    }

    func primarySide() -> PrimarySide { PrimarySide(store: PairingStore(dir: tempDir()), core: core, code: code, size: size) }

    private func isDone(_ s: PairPrimaryState) -> Bool {
        if case .done = s { return true }
        return false
    }

    private func isDone(_ s: PairSecondaryState) -> Bool {
        if case .done = s { return true }
        return false
    }

    func testPairingTransfersTheDataAndAddsTheDeviceWithItsProof() async throws {
        let run = Pairing(self)
        let (p, s) = await run.go()
        guard case .done(let name, _, let confirmed, let snapshotAt) = p else { return XCTFail("\(p)") }
        XCTAssertTrue(isDone(s), "\(s)")
        XCTAssertEqual(name, "Handy B")
        XCTAssertTrue(confirmed)
        XCTAssertEqual(run.primarySide.data, run.secondarySide.staged)
        let offer = try XCTUnwrap(run.secondarySide.offers.first)
        XCTAssertEqual(run.secondarySide.offers.count, 1)
        XCTAssertEqual(offer.size, Int64(size))
        XCTAssertEqual(PairContent.of(offer.media), .previews)
        XCTAssertEqual(offer.createdAt, snapshotAt)
        XCTAssertTrue(offer.resumable)
        XCTAssertEqual(run.secondarySide.shownAccount, "Anna")
        let request = try XCTUnwrap(run.primarySide.requests.first)
        XCTAssertEqual(request.sizes, PairSizes(previews: 300_000, full: Int64(size)))
        XCTAssertFalse(request.relay)
        XCTAssertNil(request.resume)
        let version = await ownVersion
        XCTAssertEqual(version, 2)
        let finalized = try XCTUnwrap(run.secondarySide.finalized)
        XCTAssertEqual(finalized.version, 2)
        XCTAssertTrue(finalized.devices.contains { $0.key == device.publicKey.hex && !$0.primary })
        XCTAssertEqual(run.secondarySide.discarded, 0)
        XCTAssertEqual(run.primarySide.releases, [false])
        XCTAssertNil(run.primarySide.store.outgoing())
        XCTAssertNil(run.secondarySide.store.partial(account: account.publicKey.hex, primary: account.publicKey.hex))
    }

    func testPrimaryDeclines() async {
        let side = primarySide()
        side.answer = nil
        let run = Pairing(self, primarySide: side)
        let (p, s) = await run.go()
        XCTAssertEqual(p, .failed(reason: PairProtocol.Reason.declined, fromPeer: false))
        XCTAssertEqual(s, .failed(reason: PairProtocol.Reason.declined, fromPeer: true))
        let version = await ownVersion
        XCTAssertEqual(version, 1)
        XCTAssertGreaterThan(run.secondarySide.discarded, 0)
    }

    func testNewDeviceDeclinesAndTheKeyStaysUsable() async {
        let declining = SecondarySide(store: PairingStore(dir: tempDir()))
        declining.confirmAnswer = false
        let first = Pairing(self, secondarySide: declining)
        let (p, s) = await first.go()
        XCTAssertEqual(p, .failed(reason: PairProtocol.Reason.declined, fromPeer: true))
        XCTAssertEqual(s, .failed(reason: PairProtocol.Reason.declined, fromPeer: false))
        let version = await ownVersion
        XCTAssertEqual(version, 1)
        XCTAssertEqual(first.primarySide.releases, [false])
        let (p2, s2) = await Pairing(self).go()
        XCTAssertTrue(isDone(p2))
        XCTAssertTrue(isDone(s2))
    }

    func testAtMostFourHandhelds() async throws {
        for _ in 0..<3 {
            let d = KeyPair.generate()
            let added = await core.addOwnDevice(key: d.publicKey, kind: DeviceListBody.phone, proof: try DeviceListBody.proof(deviceKeys: d, account: account.publicKey))
            XCTAssertNotNil(added)
        }
        let (p, s) = await Pairing(self).go()
        XCTAssertEqual(p, .failed(reason: PairProtocol.Reason.limit, fromPeer: false))
        XCTAssertEqual(s, .failed(reason: PairProtocol.Reason.limit, fromPeer: true))
    }

    func testARemovedKeyCannotComeBack() async {
        let (first, _) = await Pairing(self).go()
        XCTAssertTrue(isDone(first))
        let removed = await core.removeOwnDevice(device.publicKey.hex)
        XCTAssertNotNil(removed)
        let (p, s) = await Pairing(self).go()
        XCTAssertEqual(p, .failed(reason: PairProtocol.Reason.revoked, fromPeer: false))
        XCTAssertEqual(s, .failed(reason: PairProtocol.Reason.revoked, fromPeer: true))
    }

    func testWithoutTheSecretTheNewDeviceDoesNotAnswer() async {
        let run = Pairing(self)
        let primary = await run.primary(run.newWire(), primarySecret: Crypto.randomBytes(16))
        let secondary = run.secondary!
        async let s = secondary.run()
        let p = await primary.run()
        // Das neue Gerät wartet weiter auf das richtige Hauptgerät – bis es jemand abbricht.
        secondary.cancel()
        _ = await s
        XCTAssertEqual(p, .failed(reason: PairProtocol.Reason.timeout, fromPeer: false))
        let version = await ownVersion
        XCTAssertEqual(version, 1)
    }

    func testLostChunksAreSentAgain() async {
        let run = Pairing(self)
        let w = run.newWire()
        let chunk = Int64(PairProtocol.dataChunk)
        w.dropData = { $0 % (chunk * 3) == chunk }
        let (p, s) = await run.go(w)
        XCTAssertTrue(isDone(p), "\(p)")
        XCTAssertTrue(isDone(s), "\(s)")
        XCTAssertEqual(run.primarySide.data, run.secondarySide.staged)
    }

    func testAListWithoutTheNewDeviceIsRefused() async {
        let run = Pairing(self)
        let w = run.newWire()
        let before = await core.ownList()!
        w.tamperList = (before.body, before.sig)
        let (_, s) = await run.go(w)
        XCTAssertEqual(s, .failed(reason: PairProtocol.Reason.badList, fromPeer: false))
        XCTAssertGreaterThan(run.secondarySide.discarded, 0)
    }

    func testFullSizeCanBeChosenOverADirectLink() async {
        let side = primarySide()
        side.answer = .full
        let run = Pairing(self, primarySide: side)
        let (p, s) = await run.go()
        XCTAssertTrue(isDone(p), "\(p)")
        XCTAssertTrue(isDone(s), "\(s)")
        XCTAssertEqual(run.primarySide.prepared, [.full])
        XCTAssertEqual(run.secondarySide.offers.map { PairContent.of($0.media) }, [.full])
    }

    func testOverTheMeshNodeOnlyTextsAndPreviewsComeAlong() async {
        let side = primarySide()
        side.answer = .full
        let run = Pairing(self, primarySide: side)
        let w = run.newWire()
        w.direct = false
        let (p, s) = await run.go(w)
        XCTAssertTrue(isDone(p), "\(p)")
        XCTAssertTrue(isDone(s), "\(s)")
        XCTAssertEqual(run.primarySide.requests.first?.relay, true)
        XCTAssertEqual(run.primarySide.prepared, [.previews])
        XCTAssertEqual(run.secondarySide.offers.map { PairContent.of($0.media) }, [.previews])
    }

    /// Abbruch beim Übertragen: Beide behalten ihren Teil; mit einer neuen Leitung setzt das Hauptgerät am letzten geprüften Block
    /// fort, ohne neue Datei und ohne erneute Rückfrage am neuen Gerät.
    func testAnAbortedTransferResumesAtTheLastCheckedBlock() async throws {
        let run = Pairing(self)
        let secondary = run.secondary!
        async let s = secondary.run()
        // 50 Stücke = gut 1,5 MiB: der erste Block ist geprüft, der zweite nicht.
        let cut = run.newWire()
        cut.cutAfter = 50
        let first = await run.primary(cut)
        let p1 = await first.run()
        XCTAssertEqual(p1, .failed(reason: PairProtocol.Reason.disconnected, fromPeer: false))
        XCTAssertEqual(run.primarySide.releases, [true])
        XCTAssertNotNil(run.primarySide.store.outgoing())
        // Das neue Gerät wartet mit demselben Code.
        let deadline = Date().addingTimeInterval(5)
        while Date() < deadline {
            if case .interrupted = secondary.state { break }
            try await Task.sleep(nanoseconds: 20_000_000)
        }
        guard case .interrupted(_, let received, _, _) = secondary.state else { return XCTFail("\(secondary.state)") }
        XCTAssertGreaterThan(received, 0)
        let second = await run.primary(run.newWire())
        let p2 = await second.run()
        let s2 = await s
        XCTAssertTrue(isDone(p2), "\(p2)")
        XCTAssertTrue(isDone(s2), "\(s2)")
        XCTAssertEqual(run.primarySide.prepared.count, 1, "dieselbe Datei")
        XCTAssertEqual(run.secondarySide.offers.count, 1, "keine zweite Rückfrage")
        XCTAssertEqual(run.primarySide.requests.last?.resume?.have, Int64(PairProtocol.minBlock))
        XCTAssertEqual(run.primarySide.data, run.secondarySide.staged)
    }

    func testCancellingDeletesBothSides() async {
        let run = Pairing(self)
        let w = run.newWire()
        w.onChunk = { [unowned w] n in if n == 40 { w.primary.cancel() } }
        let (p, s) = await run.go(w)
        XCTAssertEqual(p, .failed(reason: PairProtocol.Reason.cancelled, fromPeer: false))
        XCTAssertEqual(s, .failed(reason: PairProtocol.Reason.cancelled, fromPeer: true))
        XCTAssertEqual(run.primarySide.releases, [false])
        XCTAssertNil(run.primarySide.store.outgoing())
        XCTAssertFalse(FileManager.default.fileExists(atPath: run.secondarySide.store.inFile.path))
    }

    func testLeavingThePageOnlyPauses() async {
        let run = Pairing(self)
        let w = run.newWire()
        let secondary = run.secondary!
        w.onChunk = { n in if n == 40 { secondary.cancel(keep: true) } }
        let (p, s) = await run.go(w)
        XCTAssertEqual(p, .failed(reason: PairProtocol.Reason.paused, fromPeer: true))
        XCTAssertEqual(s, .failed(reason: PairProtocol.Reason.paused, fromPeer: false))
        XCTAssertEqual(run.primarySide.releases, [true])
        XCTAssertNotNil(run.primarySide.store.outgoing())
        XCTAssertNotNil(run.secondarySide.store.partial(account: account.publicKey.hex, primary: account.publicKey.hex))
        XCTAssertEqual(run.secondarySide.discarded, 0)
    }
}
