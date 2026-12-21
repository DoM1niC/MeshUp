import Foundation
import XCTest
@testable import MeshUpCore

/// Konto umziehen (MoveSessionTest der App): altes und neues Handy über eine Verbindung im Speicher, mit echter Ablage des
/// empfangenen Teils ([PairingStore]) – QR-Code, Zahl (richtig, falsch, wieder richtig), Ablehnen, Abbruch mit Fortsetzen,
/// verlorene Bestätigung (das neue Handy startet trotzdem mit dem Konto), Abbruch nach dem Vorbereiten und ein zweites Gerät per
/// Zahl.
final class MoveSessionTests: XCTestCase {
    private let account = KeyPair.generate()
    private let device = KeyPair.generate()
    private let secret = Crypto.randomBytes(16)
    private lazy var code = MoveCode(device: device.publicKey, secret: secret, addresses: [], name: "Neues Handy")
    /// Kurz, aber nicht zu knapp: unter starker Last (volle Suite neben Builds) liefen die knapperen Grenzen ab.
    private let fast = PairTimeouts(info: 3, confirm: 5, stall: 5, resend: 1, stage: 4, finish: 3, direct: 0.6)
    private let size = 2 * PairProtocol.minBlock + 300_000
    private var dirs = [URL]()

    override func tearDown() {
        for d in dirs { try? FileManager.default.removeItem(at: d) }
        super.tearDown()
    }

    private func newDir() -> URL {
        let d = FileManager.default.temporaryDirectory.appendingPathComponent("move-\(UUID().uuidString)", isDirectory: true)
        try? FileManager.default.createDirectory(at: d, withIntermediateDirectories: true)
        dirs.append(d)
        return d
    }

    /// Altes Handy: Antworten, gebaute Datei, Festhalten.
    final class OldSide: MoveSenderHooks, @unchecked Sendable {
        let dir: URL
        let store: PairingStore
        let size: Int
        var typed: @Sendable (Int) async -> String? = { _ in nil }
        var options: MoveOptions? = MoveOptions(media: true, videos: false)
        var holds = 0
        var prepared = 0
        var commits = 0
        var commitOk = true
        var data = Data()

        init(dir: URL, size: Int) {
            self.dir = dir
            self.size = size
            store = PairingStore(dir: dir)
        }

        func number(attempt: Int) async -> String? { await typed(attempt) }
        func estimate() async throws -> MoveSizes { MoveSizes(full: Int64(size), videos: 100, bare: 1_000) }
        func confirm(name: String, kind: Int, sizes: MoveSizes) async -> MoveOptions? { options }
        func hold() async { holds += 1 }

        func prepare(options: MoveOptions, progress: @escaping @Sendable (Double) -> Void) async throws -> PairArchive {
            prepared += 1
            data = Crypto.randomBytes(size)
            let file = dir.appendingPathComponent("out.meshup")
            try data.write(to: file)
            return try store.oneOff(file)
        }

        func commit() async -> Bool {
            commits += 1
            return commitOk
        }

        func progress(sent: Int64, total: Int64) {}
    }

    /// Neues Handy: Rückfrage, Teilstand in der Ablage, was es vorbereiten würde.
    final class NewSide: MoveReceiverHooks, @unchecked Sendable {
        let store: PairingStore
        let lock = NSLock()
        var accept = true
        var stageResult: Int?
        var confirms = [MoveOptions]()
        var accounts = [String]()
        var staged: Data?
        var unstaged = 0

        init(dir: URL) { store = PairingStore(dir: dir) }

        func partial(account: String) -> PairPartial? { store.partial(account: account, primary: account) }

        func confirm(accountName: String, from: String, offer: PairOffer, options: MoveOptions) async -> Bool {
            lock.withLock {
                confirms.append(options)
                accounts.append("\(accountName)/\(from)")
            }
            return accept
        }

        func checkSpace(size: Int64) -> Int? { nil }

        func openSink(account: String, accountName: String, offer: PairOffer) throws -> PairSink {
            try store.openSink(account: account, primary: account, accountName: accountName, offer: offer)
        }

        func stage(account: String) async -> Int? {
            staged = try? Data(contentsOf: store.inFile)
            return stageResult
        }

        func unstage() { unstaged += 1 }

        func discard(keep: Bool) {
            if !keep { store.dropIncoming() }
        }

        func progress(received: Int64, total: Int64) {}
    }

    /// Verbindung im Speicher zwischen [from] (altes Handy) und dem neuen; mit Störungen.
    final class Wire: @unchecked Sendable {
        let fromId: String
        let deviceId: String
        /// Nach so vielen Datenstücken reißt sie ab.
        let cutAfter: Int
        /// STAGED geht hinaus, kommt aber nie an – gleich danach reißt die Verbindung ab.
        let loseStaged: Bool
        var sender: MoveSender!
        var receiver: MoveReceiver!
        private let lock = NSLock()
        private var down = false
        private var chunks = 0
        private var _accepts = [Int64]()
        private var _cancels = [Int]()

        init(from: KeyPair, deviceId: String, cutAfter: Int = -1, loseStaged: Bool = false) {
            fromId = from.publicKey.hex
            self.deviceId = deviceId
            self.cutAfter = cutAfter
            self.loseStaged = loseStaged
        }

        var accepts: [Int64] { lock.withLock { _accepts } }
        var cancels: [Int] { lock.withLock { _cancels } }
        var isDown: Bool { lock.withLock { down } }

        func cut() {
            lock.withLock { down = true }
            sender.deliver(.down(peer: deviceId))
            receiver.deliver(.down(peer: fromId))
        }

        struct ToNew: PairLink {
            let wire: Wire
            func send(_ message: PairMessage) async -> Bool {
                if wire.isDown { return false }
                wire.receiver.deliver(.message(peer: wire.fromId, message))
                return true
            }

            func sendData(offset: Int64, bytes: Data) async -> Bool {
                if wire.isDown { return false }
                let n = wire.lock.withLock { () -> Int in
                    wire.chunks += 1
                    return wire.chunks
                }
                if wire.cutAfter >= 0, wire.cutAfter < n {
                    wire.cut()
                    return true
                }
                wire.receiver.deliver(.data(peer: wire.fromId, offset: offset, bytes: bytes))
                return true
            }

            func isDirect() async -> Bool { true }
        }

        struct ToOld: PairLink {
            let wire: Wire
            func send(_ message: PairMessage) async -> Bool {
                if wire.isDown { return false }
                wire.lock.withLock {
                    if message.t == PairProtocol.Kind.accept { wire._accepts.append(message.size) }
                    if message.t == PairProtocol.Kind.cancel { wire._cancels.append(message.reason) }
                }
                if wire.loseStaged, message.t == MoveProtocol.Kind.staged {
                    wire.cut()
                    return true
                }
                wire.sender.deliver(.message(peer: wire.deviceId, message))
                return true
            }

            func sendData(offset: Int64, bytes: Data) async -> Bool { false }
            func isDirect() async -> Bool { true }
        }

        var toNew: PairLink { ToNew(wire: self) }
        var toOld: PairLink { ToOld(wire: self) }
    }

    /// Ein neues Handy (ein Lauf); alte Handys verbinden sich nacheinander über neue Leitungen.
    final class Move: @unchecked Sendable {
        let old: OldSide
        let new: NewSide
        let lock = NSLock()
        private var current: Wire?
        private var wires = [String: Wire]()
        private(set) var receiver: MoveReceiver!

        init(old: OldSide, new: NewSide) {
            self.old = old
            self.new = new
        }

        func link(_ peer: String) -> PairLink {
            lock.withLock { (wires[peer] ?? current)!.toOld }
        }

        func use(_ w: Wire) {
            lock.withLock {
                current = w
                wires[w.fromId] = w
            }
        }

        func makeReceiver(code: MoveCode, timeouts: PairTimeouts) {
            receiver = MoveReceiver(code: code, linkTo: { [unowned self] in self.link($0) }, hooks: new, timeouts: timeouts)
        }
    }

    private func makeMove(finish: TimeInterval? = nil) -> Move {
        let m = Move(old: OldSide(dir: newDir(), size: size), new: NewSide(dir: newDir()))
        var t = fast
        if let finish { t.finish = finish }
        m.makeReceiver(code: code, timeouts: t)
        return m
    }

    private func wire(from: KeyPair? = nil, cutAfter: Int = -1, loseStaged: Bool = false) -> Wire {
        Wire(from: from ?? account, deviceId: device.publicKey.hex, cutAfter: cutAfter, loseStaged: loseStaged)
    }

    private func sender(_ move: Move, _ w: Wire, auth: MoveSender.Auth? = nil, resume: MoveSender.Resume? = nil,
                        hooks: MoveSenderHooks? = nil, from: KeyPair? = nil) -> MoveSender {
        w.receiver = move.receiver
        w.sender = MoveSender(device: device.publicKey, account: (from ?? account).publicKey, auth: auth ?? .code(secret: secret), link: w.toNew,
                              accountName: "Anna", ownName: "Altes Handy", deviceName: code.name, hooks: hooks ?? move.old,
                              resume: resume, timeouts: fast)
        move.use(w)
        return w.sender
    }

    private func start(_ move: Move) -> Task<MoveReceiver.State, Never> {
        let r = move.receiver!
        return Task.detached { await r.run() }
    }

    /// Die Zahl, die das neue Handy gerade zeigt (wartet kurz darauf).
    static func shownNumber(_ receiver: MoveReceiver) async -> String {
        for _ in 0..<300 {
            if case .number(let n, _) = receiver.state { return n }
            try? await Task.sleep(nanoseconds: 10_000_000)
        }
        XCTFail("keine Zahl gezeigt")
        return ""
    }

    private func waitFor(_ receiver: MoveReceiver, _ check: (MoveReceiver.State) -> Bool) async {
        for _ in 0..<1000 {
            if check(receiver.state) { return }
            try? await Task.sleep(nanoseconds: 10_000_000)
        }
        XCTFail("Zustand nicht erreicht: \(receiver.state)")
    }

    private func isDone(_ s: MoveSender.State) -> Bool {
        if case .done = s { return true }
        return false
    }

    private func isDone(_ s: MoveReceiver.State) -> Bool {
        if case .done = s { return true }
        return false
    }

    private func failure(_ s: MoveSender.State) -> (reason: Int, fromPeer: Bool, unsure: Bool)? {
        if case .failed(let r, let p, let u) = s { return (r, p, u) }
        return nil
    }

    func testQrCodeMovesTheAccountAndCommitsOnlyAfterStaged() async {
        let move = makeMove()
        let r = start(move)
        let result = await sender(move, wire()).run()
        let received = await r.value
        XCTAssertTrue(isDone(result), "\(result)")
        XCTAssertEqual(received, .done(accountName: "Anna"))
        XCTAssertEqual(move.old.data, move.new.staged)
        XCTAssertEqual(move.old.holds, 1)
        XCTAssertEqual(move.old.commits, 1)
        XCTAssertEqual(move.new.confirms, [MoveOptions(media: true, videos: false)])
        XCTAssertEqual(move.new.accounts, ["Anna/Altes Handy"])
        XCTAssertEqual(move.new.unstaged, 0)
    }

    func testWrongSecretIsIgnoredAndNothingIsHeld() async {
        let move = makeMove()
        let r = start(move)
        let s = sender(move, wire(), auth: .code(secret: Crypto.randomBytes(16)))
        let result = await s.run()
        XCTAssertEqual(failure(result)?.reason, PairProtocol.Reason.timeout)
        XCTAssertFalse(s.verified)
        XCTAssertEqual(move.old.holds, 0)
        XCTAssertEqual(move.receiver.state, .waiting)
        move.receiver.cancel()
        if case .failed = await r.value {} else { XCTFail("nicht abgebrochen") }
    }

    func testNumberMatchesOnBothSidesAndMovesTheAccount() async {
        let move = makeMove()
        let r = start(move)
        let receiver = move.receiver!
        move.old.typed = { _ in
            let n = await MoveSessionTests.shownNumber(receiver)
            return "\(n.prefix(3)) \(n.dropFirst(3))"
        }
        let result = await sender(move, wire(), auth: .number).run()
        XCTAssertTrue(isDone(result), "\(result)")
        let finalState = await r.value
        XCTAssertTrue(isDone(finalState), "\(finalState)")
        XCTAssertEqual(move.old.commits, 1)
    }

    func testWrongNumberFailsAfterThreeTriesAndTheNewPhoneKeepsWaiting() async {
        let move = makeMove()
        let r = start(move)
        let receiver = move.receiver!
        let tries = Tries()
        move.old.typed = { attempt in
            tries.add(attempt)
            let shown = await MoveSessionTests.shownNumber(receiver)
            let wrong = String((Int(shown)! + 1) % 1_000_000)
            return String(repeating: "0", count: 6 - wrong.count) + wrong
        }
        let first = await sender(move, wire(), auth: .number).run()
        XCTAssertEqual(failure(first)?.reason, MoveProtocol.wrongNumber)
        XCTAssertEqual(tries.all, [1, 2, 3])
        XCTAssertEqual(move.old.holds, 0)
        // Das neue Handy wartet weiter – ein neuer Versuch mit der richtigen Zahl klappt.
        await waitFor(receiver) { $0 == .waiting }
        move.old.typed = { _ in await MoveSessionTests.shownNumber(receiver) }
        let second = await sender(move, wire(), auth: .number).run()
        XCTAssertTrue(isDone(second), "\(second)")
        let finalState = await r.value
        XCTAssertTrue(isDone(finalState), "\(finalState)")
    }

    func testDeclineOnTheNewPhoneLeavesTheOldOneUncommitted() async {
        let move = makeMove()
        move.new.accept = false
        let r = start(move)
        let result = await sender(move, wire()).run()
        let failed = failure(result)
        XCTAssertEqual(failed?.reason, PairProtocol.Reason.declined)
        XCTAssertEqual(failed?.fromPeer, true)
        XCTAssertEqual(failed?.unsure, false)
        XCTAssertEqual(move.old.commits, 0)
        XCTAssertEqual(move.old.holds, 1)
        let received = await r.value
        XCTAssertEqual(received, .failed(reason: PairProtocol.Reason.declined, fromPeer: false))
        XCTAssertNil(move.new.staged)
    }

    func testDeclineOnTheOldPhoneNeverHolds() async {
        let move = makeMove()
        move.old.options = nil
        let r = start(move)
        let result = await sender(move, wire()).run()
        XCTAssertEqual(failure(result)?.reason, PairProtocol.Reason.declined)
        XCTAssertEqual(move.old.holds, 0)
        XCTAssertEqual(move.old.prepared, 0)
        let received = await r.value
        XCTAssertEqual(received, .failed(reason: PairProtocol.Reason.declined, fromPeer: true))
    }

    func testInterruptedTransferResumesWithoutNewQuestionsOrFile() async {
        let move = makeMove()
        let r = start(move)
        let first = sender(move, wire(cutAfter: 50))
        let cut = await first.run()
        XCTAssertEqual(failure(cut)?.reason, PairProtocol.Reason.disconnected)
        XCTAssertTrue(first.verified)
        await waitFor(move.receiver) { if case .interrupted = $0 { return true } else { return false } }
        let again = wire()
        let second = sender(move, again, auth: .known, resume: MoveSender.Resume(options: first.options!, archive: first.archive))
        let result = await second.run()
        XCTAssertTrue(isDone(result), "\(result)")
        let finalState = await r.value
        XCTAssertTrue(isDone(finalState), "\(finalState)")
        XCTAssertEqual(move.old.prepared, 1)
        XCTAssertEqual(move.old.holds, 1)
        XCTAssertEqual(move.new.confirms.count, 1)
        XCTAssertEqual(again.accepts.count, 1)
        XCTAssertGreaterThan(again.accepts.first ?? 0, 0, "fortgesetzt ab \(again.accepts)")
        XCTAssertEqual(move.old.data, move.new.staged)
    }

    func testLostStagedLeavesTheOldPhoneUnsureButTheNewOneStartsWithTheAccount() async {
        let move = makeMove()
        let r = start(move)
        let result = await sender(move, wire(loseStaged: true)).run()
        XCTAssertEqual(failure(result)?.unsure, true, "\(result)")
        XCTAssertEqual(move.old.commits, 0)
        // STAGED ging hinaus: A könnte sich festgelegt haben – das neue Handy startet mit dem Konto.
        let received = await r.value
        XCTAssertEqual(received, .done(accountName: "Anna"))
        XCTAssertEqual(move.new.unstaged, 0)
    }

    func testReconnectAfterLostStagedGetsStagedAgainAndCommits() async {
        let move = makeMove(finish: 5)
        let r = start(move)
        let first = sender(move, wire(loseStaged: true))
        let lost = await first.run()
        XCTAssertEqual(failure(lost)?.unsure, true)
        let second = sender(move, wire(), auth: .known, resume: MoveSender.Resume(options: first.options!, archive: first.archive))
        let result = await second.run()
        XCTAssertTrue(isDone(result), "\(result)")
        XCTAssertEqual(move.old.commits, 1)
        XCTAssertEqual(move.old.prepared, 1)
        let finalState = await r.value
        XCTAssertTrue(isDone(finalState), "\(finalState)")
    }

    func testStaleTimeoutCancelAfterStagingDoesNotDropTheAccount() async {
        let move = makeMove(finish: 5)
        let r = start(move)
        let first = sender(move, wire(loseStaged: true))
        let lostFirst = await first.run()
        XCTAssertEqual(failure(lostFirst)?.unsure, true)
        // Ein CANCEL wegen Zeitüberschreitung aus einem früheren Anlauf trifft erst nach dem Vorbereiten ein.
        move.receiver.deliver(.message(peer: account.publicKey.hex, .cancel(PairProtocol.Reason.timeout)))
        let second = sender(move, wire(), auth: .known, resume: MoveSender.Resume(options: first.options!, archive: first.archive))
        let result = await second.run()
        XCTAssertTrue(isDone(result), "\(result)")
        XCTAssertEqual(move.old.commits, 1)
        let received = await r.value
        XCTAssertEqual(received, .done(accountName: "Anna"))
        XCTAssertEqual(move.new.unstaged, 0)
    }

    func testTimeoutIsNotSentAsCancel() async {
        let move = makeMove()
        let r = start(move)
        // Falsches Geheimnis: N antwortet nicht, A läuft in die Zeitüberschreitung – ohne CANCEL an N.
        let w = wire()
        let result = await sender(move, w, auth: .code(secret: Crypto.randomBytes(16))).run()
        XCTAssertEqual(failure(result)?.reason, PairProtocol.Reason.timeout)
        XCTAssertEqual(move.receiver.state, .waiting)
        move.receiver.cancel()
        _ = await r.value
    }

    func testFailedStagingCancelsAndTheOldPhoneStays() async {
        let move = makeMove()
        move.new.stageResult = MoveProtocol.otherAccount
        let r = start(move)
        let result = await sender(move, wire()).run()
        let failed = failure(result)
        XCTAssertEqual(failed?.reason, MoveProtocol.otherAccount)
        XCTAssertEqual(failed?.fromPeer, true)
        XCTAssertEqual(failed?.unsure, false)
        XCTAssertEqual(move.old.commits, 0)
        let received = await r.value
        XCTAssertEqual(received, .failed(reason: MoveProtocol.otherAccount, fromPeer: false))
    }

    func testCommitFailureCancelsAndTheNewPhoneDropsWhatItPrepared() async {
        let move = makeMove()
        move.old.commitOk = false
        let r = start(move)
        let result = await sender(move, wire()).run()
        XCTAssertEqual(failure(result)?.reason, PairProtocol.Reason.failed)
        // N weiß per CANCEL Bescheid – keine Frage „Umzug fertig?“, die A doch noch löschen könnte.
        XCTAssertEqual(failure(result)?.unsure, false)
        let received = await r.value
        XCTAssertEqual(received, .failed(reason: PairProtocol.Reason.failed, fromPeer: true))
        XCTAssertEqual(move.new.unstaged, 1)
    }

    func testSecondPhoneByNumberGetsBusyWhileTheFirstIsBeingVerified() async {
        let move = makeMove()
        let r = start(move)
        let receiver = move.receiver!
        let intruder = KeyPair.generate()
        let gate = Gate()
        move.old.typed = { _ in
            let shown = await MoveSessionTests.shownNumber(receiver)
            await gate.wait()
            return shown
        }
        let first = sender(move, wire(), auth: .number)
        let running = Task.detached { await first.run() }
        _ = await MoveSessionTests.shownNumber(receiver)
        // Ein zweites Gerät meldet sich per Zahl, während die erste Zahl offen ist.
        let otherHooks = OldSide(dir: newDir(), size: size)
        otherHooks.typed = { _ in "000000" }
        let other = wire(from: intruder)
        let second = sender(move, other, auth: .number, hooks: otherHooks, from: intruder)
        let busy = await second.run()
        XCTAssertEqual(failure(busy)?.reason, MoveProtocol.busy)
        await gate.open()
        let result = await running.value
        XCTAssertTrue(isDone(result), "\(result)")
        let finalState = await r.value
        XCTAssertTrue(isDone(finalState), "\(finalState)")
    }

    func testNumberIsBoundToKeysAndNonces() {
        let a = Crypto.randomBytes(32)
        let b = Crypto.randomBytes(32)
        let na = Crypto.randomBytes(32)
        let nb = Crypto.randomBytes(32)
        let n = MoveProtocol.number(account: a, device: b, accountNonce: na, deviceNonce: nb)
        XCTAssertEqual(n.count, 6)
        XCTAssertTrue(n.allSatisfy(\.isNumber))
        XCTAssertEqual(n, MoveProtocol.number(account: a, device: b, accountNonce: na, deviceNonce: nb))
        XCTAssertTrue(MoveProtocol.matches("\(n.prefix(3)) \(n.dropFirst(3))", n))
        XCTAssertTrue(MoveProtocol.matches("\(n.prefix(3))-\(n.dropFirst(3))", n))
        XCTAssertFalse(MoveProtocol.matches(String(n.dropLast()), n))
        let others = Set((0..<20).map { _ in MoveProtocol.number(account: a, device: b, accountNonce: na, deviceNonce: Crypto.randomBytes(32)) })
        XCTAssertGreaterThan(others.count, 15, "Zahlen hängen von der Zufallszahl ab")
        XCTAssertTrue(MoveProtocol.verifyCommit(account: a, device: b, nonce: na, commit: MoveProtocol.commit(account: a, device: b, nonce: na)))
        XCTAssertFalse(MoveProtocol.verifyCommit(account: a, device: b, nonce: nb, commit: MoveProtocol.commit(account: a, device: b, nonce: na)))
        XCTAssertFalse(MoveProtocol.verifyCommit(account: b, device: a, nonce: na, commit: MoveProtocol.commit(account: a, device: b, nonce: na)))
    }
}

/// Versuche der Zahl, aus einer anderen Task gezählt.
private final class Tries: @unchecked Sendable {
    private let lock = NSLock()
    private var items = [Int]()

    func add(_ i: Int) { lock.withLock { items.append(i) } }
    var all: [Int] { lock.withLock { items } }
}

/// Schranke: wartet, bis [open] gerufen wurde.
private actor Gate {
    private var opened = false
    private var waiters = [CheckedContinuation<Void, Never>]()

    func wait() async {
        if opened { return }
        await withCheckedContinuation { waiters.append($0) }
    }

    func open() {
        opened = true
        for w in waiters { w.resume() }
        waiters.removeAll()
    }
}
