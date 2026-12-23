import Foundation

/// Eine offene Rückfrage an die Oberfläche (CompletableDeferred der App): [ask] wartet auf [answer]; nach [close] kommt sofort
/// der Abbruchwert – auch für eine Frage, die erst danach gestellt wird (Abbrechen, während noch geschätzt wurde).
final class MoveQuestion<T: Sendable>: @unchecked Sendable {
    private let lock = NSLock()
    private var waiting: CheckedContinuation<T, Never>?
    private var closedWith: T?
    private var closed = false

    func reset() {
        lock.withLock {
            closed = false
            closedWith = nil
        }
    }

    var isOpen: Bool { lock.withLock { waiting != nil } }

    func ask() async -> T {
        await withCheckedContinuation { (c: CheckedContinuation<T, Never>) in
            let early: T? = lock.withLock {
                if closed { return closedWith }
                waiting = c
                return nil
            }
            if let early { c.resume(returning: early) }
        }
    }

    func answer(_ value: T) {
        let c = lock.withLock { () -> CheckedContinuation<T, Never>? in
            defer { waiting = nil }
            return waiting
        }
        c?.resume(returning: value)
    }

    func close(_ value: T) {
        let c = lock.withLock { () -> CheckedContinuation<T, Never>? in
            closed = true
            closedWith = value
            defer { waiting = nil }
            return waiting
        }
        c?.resume(returning: value)
    }
}

/// Konto umziehen am alten Handy (MoveManager.outgoing der App): neue Handys suchen (Weg per Zahl) bzw. mit dem Code verbinden,
/// Rückfragen, Kontodatei bauen und senden, nach Abrissen fortsetzen, festhalten – danach geht das Handy offline und setzt sich
/// zurück ([onReset], spätestens nach [resetAfter]). Die Oberfläche (Account/MoveOutView.swift) zeigt [state] und beantwortet die
/// Rückfragen; [onChange] meldet jede Änderung.
///
/// Verbunden wird nur direkt: über die WLAN-Adressen im Code (nur lokale), Bonjour oder Bluetooth – nie über den Mesh-Node. Einen
/// Hotspot des neuen Handys betritt iOS nicht selbst (NEHotspotConfiguration braucht eine eigene Berechtigung): [State.hotspot]
/// nennt Name und Passwort, der Nutzer verbindet sich in den Einstellungen.
public final class MoveOutgoing: @unchecked Sendable {
    /// Ein neues Handy in der Nähe, das auf einen Umzug wartet (Weg per Zahl).
    public struct Nearby: Sendable, Equatable, Identifiable {
        public var key: String
        public var name: String
        public var kind: Int
        public var transport: TransportKind?
        public var id: String { key }
    }

    /// Stand am alten Handy. [step] = laufender Ablauf (nil: sucht bzw. verbindet); [found] = gefundene neue Handys; [reason] =
    /// Fehler, bevor es losging; [unsure] = alles übertragen, aber nicht bestätigt – der Nutzer entscheidet; [hotspot] = der Code
    /// nennt einen Hotspot, solange keine Verbindung steht.
    public struct State: Sendable, Equatable {
        public var target = ""
        public var step: MoveSenderState?
        public var searching = false
        public var found: [Nearby] = []
        public var reason = 0
        public var reconnecting = false
        public var sent: Int64 = 0
        public var total: Int64 = 0
        public var unsure = false
        public var hotspot: MoveCode.Hotspot?
        public var transport: TransportKind?
        /// Festgehalten: Das Konto ist umgezogen, dieses Handy wird zurückgesetzt.
        public var committed = false
    }

    private struct Target: Sendable {
        var key: String
        var name: String
        var code: MoveCode?
        var device: Data
    }

    static let probeInterval: TimeInterval = 2
    static let connectTimeout: TimeInterval = 45
    /// Mit Hotspot im Code: Zeit, um ihn in den Einstellungen zu betreten.
    static let connectTimeoutHotspot: TimeInterval = 180
    static let dialInterval: TimeInterval = 6
    static let reconnectTime: TimeInterval = 3 * 60
    static let reconnectPause: TimeInterval = 2
    static let spaceReserve: Int64 = 64 * 1024 * 1024
    /// Anteil der Kontodatei am Fortschritt „wird vorbereitet“; der Rest sind die Prüfsummen.
    static let exportShare = 0.9

    /// Altes Handy: Rückfrage am neuen bis 10 min, Vorbereiten dort bis 20 min (große Datenbank, viele Medien).
    public static let timeouts = PairTimeouts(info: 30, confirm: 10 * 60, stage: 20 * 60, finish: 60)

    private let messenger: Messenger
    private let secrets: SecretStore
    private let dataDirectory: URL?
    private let ownName: String
    private let appVersion: String
    private let timeouts: PairTimeouts
    private let onChange: @Sendable () -> Void
    private let lock = NSLock()

    private var current: State?
    private var sender: MoveSender?
    /// Ein Ablauf läuft (vom Start bis zum Ende von runOut).
    private var active = false
    private var searchTask: Task<Void, Never>?
    private var stopped = false
    private var allSent = false
    private var held = false
    private var isCommitted = false
    private var resetDone = false
    private var numberAttempt = 0
    private let numberQuestion = MoveQuestion<String?>()
    private let confirmQuestion = MoveQuestion<MoveOptions?>()
    private let unsureQuestion = MoveQuestion<Bool>()

    /// Nach dem Festhalten: so bald offline, dann zurücksetzen (Tests verkürzen).
    var offlineAfter: TimeInterval = 1.5
    var resetAfter: TimeInterval = 10
    /// Zurücksetzen (App: Datenordner und Schlüssel löschen, Einrichtung zeigen) – einmal, nach dem Festhalten.
    public var onReset: (@Sendable () async -> Void)?
    /// Umzug auf ein Android-Handy: was nur die Oberfläche kennt (Hintergründe, Sätze der Hinweise).
    public var appContent: (@Sendable () async -> MoveAppContent)?

    /// [dataDirectory]: Ordner der Datenbank (Marke fürs Zurücksetzen), nil = keiner (Tests im Speicher).
    public init(messenger: Messenger, secrets: SecretStore, dataDirectory: URL?, ownName: String, appVersion: String,
                onChange: @escaping @Sendable () -> Void = {}) {
        self.messenger = messenger
        self.secrets = secrets
        self.dataDirectory = dataDirectory
        self.ownName = MoveCode.clean(ownName)
        self.appVersion = appVersion
        timeouts = MoveOutgoing.timeouts
        self.onChange = onChange
    }

    init(messenger: Messenger, secrets: SecretStore, dataDirectory: URL?, ownName: String, appVersion: String, timeouts: PairTimeouts,
         onChange: @escaping @Sendable () -> Void = {}) {
        self.messenger = messenger
        self.secrets = secrets
        self.dataDirectory = dataDirectory
        self.ownName = MoveCode.clean(ownName)
        self.appVersion = appVersion
        self.timeouts = timeouts
        self.onChange = onChange
    }

    public var state: State? { lock.withLock { current } }

    /// Festgehalten: Dieses Handy hat sein Konto abgegeben und wird zurückgesetzt.
    public var committed: Bool { lock.withLock { isCommitted } }

    /// Läuft ein Umzug (verbinden, senden, festhalten)?
    public var running: Bool { lock.withLock { active } }

    private func show(_ change: (inout State) -> Void) {
        let changed = lock.withLock { () -> Bool in
            guard var s = current else { return false }
            change(&s)
            current = s
            return true
        }
        if changed { onChange() }
    }

    private func setState(_ s: State?) {
        lock.withLock { current = s }
        onChange()
    }

    /// Warum dieses Handy gerade nicht umziehen kann; nil = es kann. Nur das Hauptgerät hat den Kontoschlüssel; läuft schon ein
    /// Umzug oder ein Backup ([backupRunning], von der App), erst das abwarten.
    public func refusal(backupRunning: Bool = false) async -> Int? {
        if !(await messenger.canMoveAccount) { return PairProtocol.Reason.notPrimary }
        if running { return MoveProtocol.busyHere }
        if backupRunning { return MoveProtocol.backupRunning }
        return nil
    }

    // ---------------------------------------------------------------- Suche (Weg per Zahl)

    /// Neue Handys in der Nähe suchen, die auf einen Umzug warten (alle [probeInterval] Sekunden fragen).
    public func search() {
        guard !running else { return }
        lock.withLock { stopped = false }
        setState(State(searching: true))
        messenger.moves.setHereHandler { [weak self] key, name, kind in self?.onHere(key, name: name, kind: kind) }
        searchTask?.cancel()
        let m = messenger
        searchTask = Task { [weak self] in
            while !Task.isCancelled {
                let keys = await m.moveProbe()
                // Wer nicht mehr verbunden ist, fällt aus der Liste.
                self?.show { s in if s.searching { s.found = s.found.filter { keys.contains($0.key) } } }
                try? await Task.sleep(nanoseconds: UInt64(MoveOutgoing.probeInterval * 1_000_000_000))
            }
        }
    }

    private func onHere(_ key: String, name: String, kind: Int) {
        let engine = messenger.engine
        Task { [weak self] in
            let transport = await engine.transport(to: key)
            self?.show { s in
                guard s.searching else { return }
                s.found = (s.found.filter { $0.key != key } + [Nearby(key: key, name: name, kind: kind, transport: transport)])
                    .sorted { $0.name.lowercased() < $1.name.lowercased() }
            }
        }
    }

    private func stopSearch() {
        searchTask?.cancel()
        searchTask = nil
        messenger.moves.setHereHandler(nil)
    }

    // ---------------------------------------------------------------- Ablauf

    /// QR-Code (bzw. Link) des neuen Handys.
    public func startCode(_ code: MoveCode) {
        start(Target(key: code.deviceKey, name: code.name, code: code, device: code.device), auth: .code(secret: code.secret))
    }

    /// Weg per Zahl: dieses neue Handy aus der Suche.
    public func startNumber(_ n: Nearby) {
        guard let device = Data(hex: n.key), device.count == MoveCode.keySize else { return }
        start(Target(key: n.key, name: n.name, code: nil, device: device), auth: .number)
    }

    private func start(_ t: Target, auth: MoveSender.Auth) {
        let started = lock.withLock { () -> Bool in
            guard !active else { return false }
            active = true
            stopped = false
            isCommitted = false
            allSent = false
            held = false
            resetDone = false
            return true
        }
        guard started else { return }
        stopSearch()
        numberQuestion.reset()
        confirmQuestion.reset()
        unsureQuestion.reset()
        setState(State(target: t.name, hotspot: t.code?.hotspot))
        Task { [weak self] in
            guard let self else { return }
            await self.runOut(t, auth)
            self.lock.withLock {
                self.sender = nil
                self.active = false
            }
            self.onChange()
            guard self.committed else { return }
            // Gleich offline: Das neue Handy meldet sich mit demselben Schlüssel am Node und bei Kontakten – beide sollen sich
            // nicht gegenseitig verdrängen. DONE ist schon hinaus (fehlt es, übernimmt das neue nach seiner Wartezeit trotzdem).
            try? await Task.sleep(nanoseconds: UInt64(self.offlineAfter * 1_000_000_000))
            await self.messenger.stop()
            // Auch ohne offene Seite bald zurücksetzen – die Seite zeigt es vorher kurz.
            try? await Task.sleep(nanoseconds: UInt64(max(0, self.resetAfter - self.offlineAfter) * 1_000_000_000))
            await self.finishAndReset()
        }
    }

    /// Zahl vom neuen Handy eingetippt (nur für den gezeigten Versuch – ein Doppeltipp verbraucht keinen zweiten).
    public func enterNumber(attempt: Int, text: String) {
        if lock.withLock({ attempt == numberAttempt }) { numberQuestion.answer(text) }
    }

    /// „Konto umziehen?“ beantwortet: mit [options] umziehen, nil = nicht.
    public func answer(_ options: MoveOptions?) {
        confirmQuestion.answer(options)
    }

    /// Alles übertragen, aber unbestätigt: läuft das Konto auf dem neuen Handy ([moved])?
    public func resolveUnsure(_ moved: Bool) {
        unsureQuestion.answer(moved)
    }

    /// Laufenden Umzug abbrechen (beide Seiten löschen ihren Teil). Ist alles übertragen, geht das nicht mehr: Das neue Handy
    /// kann schon vorbereitet haben und startet dann mit dem Konto – hier weiterzumachen ergäbe zwei Handys mit einem Schlüssel.
    public func cancel() {
        let (blocked, s) = lock.withLock { () -> (Bool, MoveSender?) in
            if allSent && active { return (true, nil) }
            stopped = true
            return (false, sender)
        }
        if blocked { return }
        numberQuestion.close(nil)
        confirmQuestion.close(nil)
        s?.cancel(keep: false)
        stopSearch()
    }

    /// Seite verlassen bzw. Ergebnis gesehen. Ein laufender Umzug bricht dabei ab – außer er ist schon festgehalten.
    public func dismiss() {
        if lock.withLock({ isCommitted || (allSent && active) }) { return }
        cancel()
        setState(nil)
    }

    /// Umgezogen: zurücksetzen ([onReset]) – nach dem Festhalten einmal, per Knopf oder nach [resetAfter].
    public func finishAndReset() async {
        let due = lock.withLock { () -> Bool in
            guard isCommitted, !resetDone else { return false }
            resetDone = true
            return true
        }
        guard due else { return }
        await onReset?()
    }

    private func runOut(_ t: Target, _ firstAuth: MoveSender.Auth) async {
        if let reason = await refusalBeforeStart() {
            show { $0.reason = reason }
            return
        }
        var auth = firstAuth
        var resume: MoveSender.Resume?
        var reconnectUntil: TimeInterval = 0
        // Die gebaute Datei – bleibt über Unterbrechungen hinweg dieselbe (dieses Handy nimmt seither nichts mehr an).
        var archive: PairArchive?
        let accountName = await messenger.profileName
        guard let account = Data(hex: messenger.myKey) else { return }
        let hooks = SenderHooks(owner: self, target: t)
        defer {
            archive?.close()
        }
        while true {
            if !(await connect(t)) {
                if lock.withLock({ stopped }) {
                    show { $0.step = .failed(reason: PairProtocol.Reason.cancelled, fromPeer: false, unsure: false); $0.reconnecting = false }
                    break
                }
                if resume == nil && auth != .known {
                    show { $0.reason = MoveProtocol.unreachable }
                    break
                }
                if PairingSession.now() < reconnectUntil { continue }
                if lock.withLock({ allSent }) {
                    if await decideUnsure() {
                        await commitAfterUnsure()
                    } else {
                        show { $0.step = .failed(reason: PairProtocol.Reason.disconnected, fromPeer: false, unsure: false); $0.unsure = false }
                    }
                    break
                }
                show { $0.step = .failed(reason: PairProtocol.Reason.disconnected, fromPeer: false, unsure: false); $0.reconnecting = false }
                break
            }
            let transport = await messenger.engine.transport(to: t.key)
            show { s in
                s.reconnecting = false
                s.hotspot = nil
                s.transport = transport
            }
            let s = MoveSender(device: t.device, account: account, auth: auth, link: messenger.moveLink(t.key), accountName: accountName,
                               ownName: ownName, deviceName: t.name, hooks: hooks, resume: resume, appVersion: appVersion,
                               timeouts: timeouts) { [weak self] st in self?.senderChanged(st) }
            let stop = lock.withLock { () -> Bool in
                sender = s
                return stopped
            }
            messenger.moves.setSender(s, peer: t.key)
            if stop { s.cancel(keep: false) }
            let watch = messenger.watchMoveLink(s) { t.key }
            let result = await s.run()
            watch.cancel()
            messenger.moves.setSender(nil, peer: nil)
            lock.withLock { sender = nil }
            archive = s.archive
            if case .done = result {
                show { $0.step = result; $0.reconnecting = false }
                break
            }
            guard case .failed(let reason, let fromPeer, let unsure) = result else { break }
            if s.verified { auth = .known }
            if let options = s.options { resume = MoveSender.Resume(options: options, archive: s.archive) }
            let stop2 = lock.withLock { stopped }
            if !stop2 && auth == .known && MoveOutgoing.resumable(reason) {
                // Neu verbinden und fortsetzen – volle Zeit nur, wenn das neue Handy in diesem Anlauf geantwortet hat (sonst liefe
                // es endlos weiter, wenn es dieses Handy nicht mehr kennt).
                let now = PairingSession.now()
                if s.verified { reconnectUntil = now + MoveOutgoing.reconnectTime }
                if now < reconnectUntil {
                    show { $0.step = nil; $0.reconnecting = true }
                    try? await Task.sleep(nanoseconds: UInt64(MoveOutgoing.reconnectPause * 1_000_000_000))
                    continue
                }
            }
            if (unsure || (lock.withLock { allSent } && MoveOutgoing.resumable(reason))) && !stop2 {
                if await decideUnsure() {
                    await commitAfterUnsure()
                } else {
                    show { $0.step = .failed(reason: reason, fromPeer: fromPeer, unsure: false); $0.unsure = false }
                }
                break
            }
            show { $0.step = result; $0.reconnecting = false }
            break
        }
        if !committed {
            let dir = await messenger.moveDirectory
            try? FileManager.default.removeItem(at: dir.appendingPathComponent("out.meshup"))
            try? FileManager.default.removeItem(at: dir.appendingPathComponent("out.meshup.tmp"))
            if lock.withLock({ held }) { await messenger.endMoveHold() }
        }
    }

    /// Am Anfang des Ablaufs: wie [refusal], nur dass dieser Ablauf selbst nicht als „läuft schon“ zählt.
    private func refusalBeforeStart() async -> Int? {
        await messenger.canMoveAccount ? nil : PairProtocol.Reason.notPrimary
    }

    private func senderChanged(_ st: MoveSenderState) {
        if case .finishing = st { lock.withLock { allSent = true } }
        if case .number(let attempt, _) = st { lock.withLock { numberAttempt = attempt } }
        show { o in
            o.step = st
            if case .sending(let sent, let total, _) = st {
                o.sent = sent
                o.total = total
            }
        }
    }

    /// Alles übertragen, aber keine Bestätigung: den Nutzer fragen, ob das Konto auf dem neuen Handy läuft.
    private func decideUnsure() async -> Bool {
        show { $0.unsure = true; $0.reconnecting = false }
        return await unsureQuestion.ask()
    }

    private func commitAfterUnsure() async {
        guard await commit() else {
            show { $0.step = .failed(reason: PairProtocol.Reason.failed, fromPeer: false, unsure: false); $0.unsure = false }
            return
        }
        show { $0.step = .done(name: $0.target); $0.unsure = false }
    }

    /// Festhalten: Beim nächsten Start werden die Kontodaten gelöscht (vorgemerkt, übersteht ein Beenden der App).
    private func commit() async -> Bool {
        do {
            if let dataDirectory { try AccountReset.schedule(dataDirectory: dataDirectory) }
        } catch {
            return false
        }
        lock.withLock { isCommitted = true }
        show { $0.committed = true }
        return true
    }

    /// Zum neuen Handy verbinden: alle WLAN-Adressen aus dem Code (nur lokale) immer wieder; Bonjour und Bluetooth finden es von
    /// selbst. Nennt der Code einen Hotspot, länger warten – der Nutzer betritt ihn in den Einstellungen. Nie über den Mesh-Node.
    private func connect(_ t: Target) async -> Bool {
        let engine = messenger.engine
        if await engine.hasLink(t.key) { return true }
        let addresses = t.code?.addresses ?? []
        let limit = t.code?.hotspot != nil ? MoveOutgoing.connectTimeoutHotspot : MoveOutgoing.connectTimeout
        let deadline = PairingSession.now() + limit
        var lastDial: TimeInterval = -.infinity
        let m = messenger
        while !lock.withLock({ stopped }) && PairingSession.now() < deadline {
            if await engine.hasLink(t.key) { return true }
            if PairingSession.now() - lastDial >= MoveOutgoing.dialInterval {
                lastDial = PairingSession.now()
                for address in addresses { Task { await m.moveDial(address) } }
            }
            try? await Task.sleep(nanoseconds: 250_000_000)
        }
        return await engine.hasLink(t.key) && !lock.withLock { stopped }
    }

    private func askNumber() async -> String? {
        if lock.withLock({ stopped }) { return nil }
        return await numberQuestion.ask()
    }

    private func askConfirm() async -> MoveOptions? {
        if lock.withLock({ stopped }) { return nil }
        return await confirmQuestion.ask()
    }

    /// Kontodatei bauen, verschlüsselt an den Geräteschlüssel des neuen Handys, und ihre Prüfsummen berechnen. [android]: die
    /// Umzugsdatei der App ([RoomArchive.writeMove]) statt der iOS-Datei.
    private func prepare(_ t: Target, _ options: MoveOptions, android: Bool, progress: @escaping @Sendable (Double) -> Void) async throws -> PairArchive {
        let dir = await messenger.moveDirectory
        let fm = FileManager.default
        try? fm.createDirectory(at: dir, withIntermediateDirectories: true)
        let needed = await messenger.moveEstimate().of(options)
        if let free = MoveOutgoing.freeSpace(dir), free < needed + MoveOutgoing.spaceReserve { throw PairFailure(PairProtocol.Reason.noSpace) }
        let tmp = dir.appendingPathComponent("out.meshup.tmp")
        let out = dir.appendingPathComponent("out.meshup")
        try? fm.removeItem(at: tmp)
        guard fm.createFile(atPath: tmp.path, contents: nil), let handle = try? FileHandle(forWritingTo: tmp) else {
            throw PairFailure(PairProtocol.Reason.failed)
        }
        do {
            if android {
                _ = try await RoomArchive.writeMove(messenger: messenger, secrets: secrets, recipient: BackupFormat.recipientForKey(t.device),
                                                    media: options.media, videos: options.videos, appVersion: appVersion,
                                                    app: await appContent?() ?? MoveAppContent(),
                                                    sink: { try handle.write(contentsOf: $0) },
                                                    progress: { progress($0 * MoveOutgoing.exportShare) })
            } else {
                _ = try await AccountBackup.write(messenger: messenger, secrets: secrets, recipient: BackupFormat.recipientForKey(t.device),
                                                  includeMedia: options.media, includeVideos: options.videos,
                                                  app: await appContent?() ?? MoveAppContent(),
                                                  sink: { try handle.write(contentsOf: $0) },
                                                  progress: { progress($0 * MoveOutgoing.exportShare) })
            }
            try handle.close()
            try? fm.removeItem(at: out)
            try fm.moveItem(at: tmp, to: out)
        } catch {
            try? handle.close()
            try? fm.removeItem(at: tmp)
            if let e = error as? BackupError, e.reason == .noSpace { throw PairFailure(PairProtocol.Reason.noSpace) }
            if (error as NSError).domain == NSCocoaErrorDomain && (error as NSError).code == NSFileWriteOutOfSpaceError {
                throw PairFailure(PairProtocol.Reason.noSpace)
            }
            throw PairFailure(PairProtocol.Reason.failed)
        }
        progress(MoveOutgoing.exportShare)
        // Prüfsummen je Block (liest die Datei einmal).
        let archive = try PairingStore(dir: dir).oneOff(out)
        progress(1)
        return archive
    }

    static func freeSpace(_ url: URL) -> Int64? {
        let values = try? url.resourceValues(forKeys: [.volumeAvailableCapacityForImportantUsageKey, .volumeAvailableCapacityKey])
        // 0 heißt hier „keine Angabe“ (nicht jedes Volume kennt sie) – dann zählt der schlicht freie Platz.
        if let important = values?.volumeAvailableCapacityForImportantUsage, important > 0 { return important }
        return values?.volumeAvailableCapacity.map(Int64.init)
    }

    static func resumable(_ reason: Int) -> Bool {
        reason == PairProtocol.Reason.disconnected || reason == PairProtocol.Reason.timeout || reason == PairProtocol.Reason.relayOnly
    }

    /// Bekommt das neue Handy mit App-Version [app] (INFO.app) die Umzugsdatei der App (Room-Datenbank, die stageImport der App
    /// liest) statt der iOS-Datei? Alles, was sich nicht als iOS meldet. Abgelehnt wird deswegen nicht mehr
    /// ([MoveProtocol.androidTarget] bleibt für frühere Versionen reserviert).
    static func androidTarget(app: String) -> Bool { !app.hasPrefix("ios-") }

    /// Rückfragen und Arbeit des alten Handys für [MoveSender].
    private final class SenderHooks: MoveSenderHooks, @unchecked Sendable {
        private weak var owner: MoveOutgoing?
        private let target: Target
        private let lock = NSLock()
        private var app = ""

        init(owner: MoveOutgoing, target: Target) {
            self.owner = owner
            self.target = target
        }

        func number(attempt: Int) async -> String? { await owner?.askNumber() }

        func estimate() async throws -> MoveSizes {
            guard let owner else { throw PairFailure(PairProtocol.Reason.cancelled) }
            return await owner.messenger.moveEstimate()
        }

        func confirm(name: String, kind: Int, sizes: MoveSizes) async -> MoveOptions? { await owner?.askConfirm() }

        /// Ab jetzt nichts mehr annehmen: Was jetzt käme, stünde nicht mehr in der Umzugsdatei.
        func hold() async {
            guard let owner else { return }
            owner.lock.withLock { owner.held = true }
            await owner.messenger.setMoveHold(true)
        }

        func prepare(options: MoveOptions, progress: @escaping @Sendable (Double) -> Void) async throws -> PairArchive {
            guard let owner else { throw PairFailure(PairProtocol.Reason.cancelled) }
            let android = MoveOutgoing.androidTarget(app: lock.withLock { app })
            return try await owner.prepare(target, options, android: android, progress: progress)
        }

        func commit() async -> Bool { await owner?.commit() ?? false }

        func progress(sent: Int64, total: Int64) {}

        /// Nach INFO, vor dem Bauen der Datei: merkt sich die App des neuen Handys (iOS- oder Android-Datei).
        func refuse(app: String, kind: Int) -> Int? {
            lock.withLock { self.app = app }
            return nil
        }
    }
}
