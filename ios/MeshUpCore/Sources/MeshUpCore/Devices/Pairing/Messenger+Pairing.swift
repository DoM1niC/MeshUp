import Foundation

/// Laufende Kopplung (gehört dem Messenger): höchstens ein Ablauf je Kern – am Hauptgerät [PairingPrimary], am neuen Gerät
/// [PairingSecondary]. Was er nicht erwartet ([PairingSession.expects]), fällt weg. Daneben das Nachladen je eigenem Gerät
/// ([MediaFetch] bzw. [MediaServe], Devices/Pairing/Messenger+MediaFetch.swift) und das Gerät, das gerade gekoppelt wird
/// (Devices/Pairing/Messenger+PairPreseal.swift).
final class PairRuntime: @unchecked Sendable {
    private let lock = NSLock()
    private var session: PairingSession?
    private var fetches = [String: PairingSession]()
    private var preparing: String?

    func set(_ s: PairingSession?) { lock.withLock { session = s } }

    func route(_ event: PairEvent) {
        lock.withLock { session }?.deliver(event)
    }

    /// Nachladen mit Gerät [peer] eintragen; false = es läuft schon eines.
    func addFetch(_ peer: String, _ s: PairingSession) -> Bool {
        lock.withLock {
            guard fetches[peer] == nil else { return false }
            fetches[peer] = s
            return true
        }
    }

    func removeFetch(_ peer: String, _ s: PairingSession) {
        lock.withLock { if fetches[peer] === s { fetches[peer] = nil } }
    }

    func fetch(_ peer: String) -> PairingSession? { lock.withLock { fetches[peer] } }

    /// Hauptgerät: Gerät, das gerade gekoppelt wird (pairingDevice der App) – es bekommt Abgleich und Brücke schon vorab.
    var pairingDevice: String? {
        get { lock.withLock { preparing } }
        set { lock.withLock { preparing = newValue } }
    }
}

extension Messenger {
    /// Darf Gerät [key] hinein (DeviceLists.refusal der App)? nil = ja, sonst [PairProtocol.Reason]. [proof] fehlt vor INFO.
    func pairRefusal(key: String, kind: Int, proof: Data?) -> Int? {
        guard isPrimary else { return PairProtocol.Reason.notPrimary }
        guard let current = ownList() else { return PairProtocol.Reason.failed }
        if current.devices.contains(where: { $0.key == key }) { return nil }
        guard key != myKey, key.count == 64, let keyBytes = Data(hex: key) else { return PairProtocol.Reason.failed }
        if store.revokedDevices(myKey).contains(key) { return PairProtocol.Reason.revoked }
        if let owner = store.deviceOwner(key), owner != myKey { return PairProtocol.Reason.foreign }
        if let proof, !DeviceListRules.verifyProof(device: keyBytes, account: identity.publicKey, proof: proof) { return PairProtocol.Reason.badProof }
        let desktop = kind == DeviceListBody.desktop
        let same = current.devices.filter { $0.desktop == desktop }.count
        if same >= (desktop ? DeviceListRules.maxDesktop : DeviceListRules.maxHandheld) { return PairProtocol.Reason.limit }
        return nil
    }

    /// Zum neuen Gerät aus [code] verbinden (PairingManager.connect der App): die WLAN-Adressen aus dem Code (nur lokale), dazu
    /// wiederholt ein Tunnel über die Mesh-Nodes; Bluetooth und Bonjour finden es von selbst. true, sobald eine Verbindung mit
    /// genau diesem Schlüssel steht.
    func pairConnect(_ code: PairCode, timeout: TimeInterval, stopped: @escaping @Sendable () -> Bool) async -> Bool {
        let key = code.deviceKey
        if await engine.hasLink(key) { return true }
        guard running else { return false }
        let deadline = Date().addingTimeInterval(timeout)
        var lastTry = Date.distantPast
        while Date() < deadline, !stopped() {
            if await engine.hasLink(key) { return true }
            if Date().timeIntervalSince(lastTry) >= PairOutgoing.dialInterval {
                lastTry = Date()
                for address in code.addresses { Task { await self.moveDial(address) } }
                await relay.connectTo(key)
            }
            try? await Task.sleep(nanoseconds: 250_000_000)
        }
        return await engine.hasLink(key)
    }

    /// Ungefähre Größe der Kopplungsdatei (für die Auswahl am Hauptgerät).
    func pairEstimate() -> PairSizes { PairingArchive.estimate(store, databasePath: configuration.databasePath) }

    /// Namen der eigenen Geräte für die Kopplungsdatei: wie hier bekannt, dazu dieses Gerät ([ownName]) und das neue.
    func pairNames(ownName: String, device: String, deviceName: String) -> [String: String] {
        var names = ownDeviceNames()
        if names[myDevice] == nil, !ownName.isEmpty { names[myDevice] = ownName }
        names[device] = deviceName
        return names
    }

    /// Gekoppelt (am Hauptgerät): Name des neuen Geräts und Zeitpunkt des Schnappschusses merken.
    func notePairedDevice(_ key: String, name: String, snapshotAt: Int64) {
        if !name.isEmpty { setOwnDeviceName(key, name) }
        if snapshotAt > 0 { Messenger.notePaired(store, device: key, since: snapshotAt) }
        emit(.changed(chat: nil))
    }

    /// Nach dem Start als frisch gekoppeltes Zweitgerät: einmal „Gerät verknüpft“ zeigen (Merker aus [PairingArchive.apply]).
    public func takePairNotice() -> Bool {
        guard store.setting(PairIncoming.noticeSetting) != nil else { return false }
        store.setSetting(PairIncoming.noticeSetting, nil)
        return true
    }
}

// ---------------------------------------------------------------- Ablage des Hauptgeräts

extension PairingStore {
    /// Gesendete Kopplungsdatei (PairingStore.Outgoing der App): für Gerät [device] des Kontos [account], Schnappschuss [snapshot].
    struct Outgoing: Codable, Equatable {
        var device: String
        var account: String
        var snapshot: String
        var createdAt: Int64
        var content: Int
        var size: Int64
        var savedAt: Int64
    }

    var outFile: URL { dir.appendingPathComponent("out.meshup") }
    private var outMeta: URL { dir.appendingPathComponent("out.state") }

    /// Gespeicherte Kopplungsdatei, solange sie nicht veraltet ist ([PairProtocol.resumeMaxAgeMs]) und die Datei vollständig da ist.
    func outgoing(now: Int64 = Store.now()) -> Outgoing? {
        guard let data = try? Data(contentsOf: outMeta), let meta = try? JSONDecoder().decode(Outgoing.self, from: data) else { return nil }
        let age = now - meta.savedAt
        guard age >= 0, age <= PairProtocol.resumeMaxAgeMs, AccountBackup.fileSize(outFile) == meta.size else { return nil }
        return meta
    }

    func saveOutgoing(_ meta: Outgoing) throws {
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        try JSONEncoder().encode(meta).write(to: outMeta, options: .atomic)
    }

    func dropOutgoing() {
        try? FileManager.default.removeItem(at: outMeta)
        try? FileManager.default.removeItem(at: outFile)
    }

    /// Gerät einer Kopplungsdatei, deren Angaben noch liegen, die aber veraltet oder unvollständig ist ([outgoing] = nil).
    func staleOutgoingDevice(now: Int64 = Store.now()) -> String? {
        guard outgoing(now: now) == nil, let data = try? Data(contentsOf: outMeta) else { return nil }
        return (try? JSONDecoder().decode(Outgoing.self, from: data))?.device
    }

    /// Die gespeicherte Datei zum Senden (liest sie einmal für die Prüfsummen).
    func archive(_ meta: Outgoing) throws -> PairFile {
        guard let snapshot = Data(hex: meta.snapshot) else { throw PairFailure(PairProtocol.Reason.failed) }
        return PairFile(try FileArchive(outFile, snapshot: snapshot, createdAt: meta.createdAt), content: PairContent.of(meta.content))
    }
}

// ---------------------------------------------------------------- Hauptgerät

/// „Gerät hinzufügen“ am Hauptgerät (PairingManager.startAdd der App): Code des neuen Geräts gescannt → verbinden, Rückfrage samt
/// Auswahl (Vorschaubilder oder volle Größe), Kopplungsdatei bauen und senden, neue Liste signieren. Reißt die Verbindung beim
/// Übertragen ab, verbindet es bis zu [reconnectTime] lang neu und setzt fort, ohne erneute Rückfrage; die Datei bleibt bis zu 48 h
/// für einen späteren Versuch mit demselben Gerät liegen.
///
/// Das neue Gerät nennt in INFO seine App: Ein iPhone/iPad bekommt die iOS-Datenbank ([PairingArchive]), ein Android-Gerät
/// die Kopplungsdatei der App mit ihrer Room-Datenbank ([RoomArchive.writePair]).
public final class PairOutgoing: @unchecked Sendable {
    /// Stand; [step] fehlt, solange verbunden wird. [reason] = Fehler, bevor der Ablauf begann; [reconnecting] = Verbindung weg,
    /// es wird neu verbunden.
    public struct State: Sendable, Equatable {
        public var code: PairCode
        public var step: PairPrimaryState?
        public var reason = 0
        public var sent: Int64 = 0
        public var total: Int64 = 0
        public var reconnecting = false

        public var connecting: Bool { step == nil && reason == 0 && !reconnecting }
    }

    /// Eigener Grund: das neue Gerät war über keinen Weg erreichbar (UNREACHABLE der App).
    public static let unreachable = 50
    /// Eigener Grund (frühere Versionen): das neue Gerät ist kein iPhone/iPad. Seit es Android-Kopplungsdateien gibt, lehnt
    /// dieses Gerät deswegen nicht mehr ab; der Wert bleibt reserviert.
    public static let otherPlatform = 51

    static let connectTimeout: TimeInterval = 60
    static let dialInterval: TimeInterval = 5
    static let reconnectTime: TimeInterval = 3 * 60
    static let reconnectPause: TimeInterval = 2

    /// Hauptgerät: Rückfrage am neuen Gerät bis 10 min, Vorbereiten dort bis 20 min.
    public static let timeouts = PairTimeouts(info: 30, confirm: 10 * 60, stage: 20 * 60, finish: 60)

    private let messenger: Messenger
    private let ownName: String
    private let appVersion: String
    private let timeouts: PairTimeouts
    private let onChange: @Sendable () -> Void
    private let store: PairingStore
    private let lock = NSLock()
    private let question = MoveQuestion<PairContent?>()

    private var current: State?
    private var task: Task<Void, Never>?
    private var session: PairingPrimary?
    private var stopped = false
    private var aborted = false
    /// Übertragen bis zur letzten Unterbrechung.
    private var sent: Int64 = 0
    private var total: Int64 = 0
    var connectTimeout = PairOutgoing.connectTimeout

    /// [dataDirectory]: Ordner der Datenbank (die Kopplungsdatei liegt daneben in „pairing“), nil = Temp-Ordner (Tests).
    /// [ownName] = Name dieses Geräts (für die Liste der eigenen Geräte am neuen).
    public init(messenger: Messenger, dataDirectory: URL?, ownName: String, appVersion: String, timeouts: PairTimeouts = PairOutgoing.timeouts,
                onChange: @escaping @Sendable () -> Void = {}) {
        self.messenger = messenger
        self.ownName = ownName
        self.appVersion = appVersion
        self.timeouts = timeouts
        self.onChange = onChange
        let base = dataDirectory ?? FileManager.default.temporaryDirectory.appendingPathComponent("meshup-\(messenger.myKey.prefix(8))", isDirectory: true)
        store = PairingStore(dir: base.appendingPathComponent("pairing", isDirectory: true))
    }

    public var state: State? { lock.withLock { current } }

    /// Läuft ein Ablauf (vom Start bis zum Ende)?
    public var running: Bool { lock.withLock { task != nil } }

    private func show(_ s: State) {
        lock.withLock { current = s }
        onChange()
    }

    /// Ein Code aus dem Scanner: Darf das Gerät hinein? nil = ja (vor dem Verbinden, ohne Zustimmung des Geräts).
    public func refusal(_ code: PairCode) async -> Int? {
        await messenger.pairRefusal(key: code.deviceKey, kind: code.kind, proof: nil)
    }

    /// Koppeln mit dem Gerät aus [code].
    public func start(_ code: PairCode) {
        let fresh = lock.withLock { () -> Bool in
            guard task == nil else { return false }
            stopped = false
            aborted = false
            current = State(code: code)
            return true
        }
        guard fresh else { return }
        question.reset()
        onChange()
        let t = Task { [weak self] () -> Void in
            guard let self else { return }
            if let reason = await self.run(code) { self.show(State(code: code, reason: reason)) }
            self.lock.withLock { self.task = nil }
            self.onChange()
        }
        lock.withLock { if current != nil { task = t } }
    }

    /// Beim Start (PairingManager der App: restorePairingDevice und cleanup): Lässt sich eine abgebrochene Kopplung fortsetzen,
    /// bekommt ihr Gerät weiter vorab, was hier geschieht (Devices/Pairing/Messenger+PairPreseal.swift); ist ihre Datei veraltet,
    /// fällt sie samt der vorab versiegelten Umschläge weg.
    public func restore() async {
        guard !running else { return }
        if let meta = store.outgoing() {
            if meta.account == messenger.myKey { await messenger.restorePairingDevice(meta.device) }
        } else if let stale = store.staleOutgoingDevice() {
            store.dropOutgoing()
            await messenger.forgetPairingDevice(stale)
        }
    }

    /// Antwort auf „Gerät hinzufügen?“: was mitkommt, nil = ablehnen.
    public func answer(_ content: PairContent?) {
        question.answer(content)
    }

    /// Abbrechen: Die Gegenseite bekommt CANCEL, die Kopplungsdatei kommt weg.
    public func cancel() {
        let s = lock.withLock { () -> PairingPrimary? in
            stopped = true
            aborted = true
            return session
        }
        question.close(nil)
        s?.cancel(keep: false)
    }

    /// Seite verlassen: abbrechen (falls noch etwas läuft) und den Stand vergessen.
    public func dismiss() async {
        if let step = state?.step, case .done = step {} else if running { cancel() }
        let t = lock.withLock { task }
        await t?.value
        lock.withLock { current = nil }
        onChange()
    }

    /// null = der Ablauf lief (Ergebnis in [state]), sonst Grund, warum er gar nicht erst begann.
    private func run(_ code: PairCode) async -> Int? {
        if let refused = await messenger.pairRefusal(key: code.deviceKey, kind: code.kind, proof: nil) { return refused }
        guard let account = Data(hex: messenger.myKey) else { return PairProtocol.Reason.failed }
        let primaryKey = messenger.identity.publicKey
        let hooks = Hooks(owner: self, code: code)
        lock.withLock {
            sent = 0
            total = 0
        }
        var lastFailureAt: Int64 = -1
        var reconnectUntil = Date.distantPast
        while true {
            guard let list = await messenger.ownList() else { return PairProtocol.Reason.failed }
            let isStopped: @Sendable () -> Bool = { [weak self] in self?.lock.withLock { self?.stopped } ?? true }
            if !(await messenger.pairConnect(code, timeout: connectTimeout, stopped: isStopped)) {
                if hooks.answered == nil { return isStopped() ? PairProtocol.Reason.cancelled : PairOutgoing.unreachable }
                if isStopped() || Date() > reconnectUntil {
                    let (wasAborted, s, t) = lock.withLock { (aborted, sent, total) }
                    if wasAborted {
                        store.dropOutgoing()
                        await messenger.forgetPairingDevice(code.deviceKey)
                    }
                    show(State(code: code, step: .failed(reason: wasAborted ? PairProtocol.Reason.cancelled : PairProtocol.Reason.disconnected, fromPeer: false),
                               sent: s, total: t))
                    return nil
                }
                continue
            }
            let primary = PairingPrimary(code: code, link: messenger.moveLink(code.deviceKey), account: account, primary: primaryKey,
                                         accountName: await messenger.profileName, currentList: (list.body, list.sig), hooks: hooks,
                                         appVersion: appVersion, timeouts: timeouts) { [weak self] step in
                guard let self else { return }
                let (s, t) = self.lock.withLock { () -> (Int64, Int64) in
                    if case .sending(let s, let t, _) = step {
                        self.sent = s
                        self.total = t
                    }
                    return (self.sent, self.total)
                }
                // Neu verbunden: Anmelden und die schon beantwortete Rückfrage zeigt die Oberfläche als „verbinde neu“.
                var again = false
                if hooks.answered != nil {
                    switch step {
                    case .authenticating, .confirm: again = true
                    default: break
                    }
                }
                self.show(State(code: code, step: step, sent: s, total: t, reconnecting: again))
            }
            let cancelled = lock.withLock { () -> Bool in
                session = primary
                return stopped
            }
            if cancelled { primary.cancel(keep: false) }
            messenger.pairings.set(primary)
            let watch = messenger.watchMoveLink(primary) { code.deviceKey }
            let result = await primary.run()
            watch.cancel()
            messenger.pairings.set(nil)
            lock.withLock { session = nil }
            let (sent, total) = lock.withLock { (self.sent, self.total) }
            if case .failed(let reason, _) = result, reason == PairProtocol.Reason.disconnected || reason == PairProtocol.Reason.timeout,
               hooks.answered != nil, !isStopped() {
                // Fortschritt seit dem letzten Abbruch: neue Frist zum Wiederverbinden.
                if sent > lastFailureAt { reconnectUntil = Date().addingTimeInterval(PairOutgoing.reconnectTime) }
                lastFailureAt = sent
                if Date() < reconnectUntil {
                    messenger.log.info("Kopplung: Verbindung weg bei \(sent) von \(total) – verbinde neu")
                    show(State(code: code, step: result, sent: sent, total: total, reconnecting: true))
                    try? await Task.sleep(nanoseconds: UInt64(PairOutgoing.reconnectPause * 1_000_000_000))
                    continue
                }
            }
            if lock.withLock({ aborted }) { store.dropOutgoing() }
            // Phase 5b: Ohne Datei für einen neuen Versuch ist die Kopplung vorbei – mit Erfolg oder ohne. Sonst bekommt das Gerät
            // weiter vorab, was hier geschieht.
            var done = false
            if case .done = result { done = true }
            if done || store.outgoing()?.device != code.deviceKey { await messenger.forgetPairingDevice(code.deviceKey) }
            if case .done(let name, _, let confirmed, let snapshotAt) = result {
                await messenger.notePairedDevice(code.deviceKey, name: name, snapshotAt: snapshotAt)
                messenger.log.info("Gerät gekoppelt (\(confirmed ? "bestätigt" : "ohne Bestätigung", privacy: .public))")
            }
            show(State(code: code, step: result, sent: sent, total: total))
            return nil
        }
    }

    /// Rückfragen und Arbeit für [PairingPrimary].
    private final class Hooks: PairingPrimaryHooks, @unchecked Sendable {
        private weak var owner: PairOutgoing?
        private let code: PairCode
        private let lock = NSLock()
        private var _answered: PairContent?
        private var _app = ""

        init(owner: PairOutgoing, code: PairCode) {
            self.owner = owner
            self.code = code
        }

        /// In diesem Lauf schon beantwortet (gilt nach einem Neuverbinden weiter).
        var answered: PairContent? { lock.withLock { _answered } }

        /// Bekommt das neue Gerät die Kopplungsdatei der App (Room) statt der iOS-Datenbank? Alles, was sich nicht als iOS
        /// meldet (INFO.app „ios-…“), ist die App.
        var android: Bool { lock.withLock { !_app.hasPrefix("ios-") } }

        func precheck(kind: Int, proof: Data, app: String) async -> Int? {
            guard let owner else { return PairProtocol.Reason.cancelled }
            lock.withLock { _app = app }
            return await owner.messenger.pairRefusal(key: code.deviceKey, kind: kind, proof: proof)
        }

        func stored() async -> PairFile? {
            guard let owner, let meta = owner.store.outgoing(), meta.device == code.deviceKey, meta.account == owner.messenger.myKey else { return nil }
            return try? owner.store.archive(meta)
        }

        func estimate() async -> PairSizes {
            await owner?.messenger.pairEstimate() ?? PairSizes(previews: 0, full: 0)
        }

        func confirm(name: String, kind: Int, request: PairRequest) async -> PairContent? {
            if let answered { return request.resume?.content ?? answered }
            let content = await owner?.question.ask() ?? nil
            lock.withLock { _answered = content }
            return content
        }

        func prepare(content: PairContent) async throws -> PairFile {
            guard let owner else { throw PairFailure(PairProtocol.Reason.cancelled) }
            owner.store.dropOutgoing()
            let m = owner.messenger
            let names = await m.pairNames(ownName: owner.ownName, device: code.deviceKey, deviceName: code.name)
            let createdAt = Store.now()
            // Was danach hier geschieht, bekommt das neue Gerät nachgeliefert (Phase 5b): ab jetzt vorab versiegelt, noch vor dem
            // Schnappschuss – lieber etwas doppelt als eine Lücke.
            await m.beginPairingDevice(code.deviceKey)
            let size = android
                ? try await RoomArchive.writePair(messenger: m, device: code.device, target: owner.store.outFile, names: names, content: content,
                                                  snapshotAt: createdAt, appVersion: owner.appVersion)
                : try await PairingArchive.write(messenger: m, device: code.device, target: owner.store.outFile, names: names,
                                                 content: content, snapshotAt: createdAt, appVersion: owner.appVersion)
            let meta = PairingStore.Outgoing(device: code.deviceKey, account: m.myKey, snapshot: Crypto.randomBytes(PairProtocol.snapshotSize).hex,
                                             createdAt: createdAt, content: content.wire, size: size, savedAt: Store.now())
            try owner.store.saveOutgoing(meta)
            m.log.info("Kopplungsdatei \(size) Byte für \(String(self.code.deviceKey.prefix(8)), privacy: .public)")
            return try owner.store.archive(meta)
        }

        func sign(kind: Int, proof: Data) async -> Result<VerifiedDeviceList, PairFailure> {
            guard let owner else { return .failure(PairFailure(PairProtocol.Reason.cancelled)) }
            let m = owner.messenger
            if let refused = await m.pairRefusal(key: code.deviceKey, kind: kind, proof: proof) { return .failure(PairFailure(refused)) }
            guard let list = await m.addOwnDevice(key: code.device, kind: kind, proof: proof) else { return .failure(PairFailure(PairProtocol.Reason.failed)) }
            return .success(list)
        }

        func release(_ file: PairFile, keep: Bool) {
            file.archive.close()
            if !keep { owner?.store.dropOutgoing() }
        }

        func progress(sent: Int64, total: Int64) {}
    }
}

// ---------------------------------------------------------------- neues Gerät

/// „Mit bestehendem Konto verknüpfen“ bei der Einrichtung (PairingManager.startLink der App): einen eigenen Kern mit frischem
/// Geräteschlüssel starten (nur im Speicher, ohne Datenbank; er hält alle Umschläge zurück – sie kommen erst beim Zweitgerät
/// an), den Code als QR zeigen und auf das Hauptgerät warten. Ist die Kopplungsdatei da, geprüft und die neue Liste signiert,
/// liegt alles bereit ([PairingArchive.finalize]); [finish] bzw. der nächste Start ([applyPending]) richtet das Gerät als
/// Zweitgerät ein. Reißt die Verbindung ab, wartet es mit demselben Code weiter und setzt fort – auch nach einem Neustart der
/// App: Solange ein Teilstand höchstens 48 Stunden alt ist (PairProtocol.resumeMaxAgeMs), zeigt es denselben Code mit demselben
/// vorläufigen Geräteschlüssel (Schlüsselbund „pair-device“), wie die App mit ihrem Teilstand.
public final class PairIncoming: @unchecked Sendable {
    /// Merker in der übernommenen Datenbank: nach dem Start einmal „Gerät verknüpft“ zeigen.
    public static let noticeSetting = "devices.pairNotice"
    static let stagedName = "pair-staged"
    static let workName = "pairing-in"
    static let spaceReserve: Int64 = 64 * 1024 * 1024

    /// Neues Gerät: Rückfrage und Bau der Datei am Hauptgerät dürfen dauern.
    public static let timeouts = PairTimeouts(info: 30, confirm: 45 * 60, stage: 20 * 60, finish: 60)

    /// Stand; [code] fehlt, solange der Kern startet.
    public struct State: Sendable, Equatable {
        public var code: PairCode?
        public var step: PairSecondaryState
    }

    private let dataDirectory: URL
    private let configuration: MessengerConfiguration
    private let secrets: SecretStore
    private let deviceName: String
    private let kind: Int
    private let appVersion: String
    private let timeouts: PairTimeouts
    private let onChange: @Sendable () -> Void
    private let lock = NSLock()
    private let device: KeyPair
    /// Geheimnis des Codes eines Teilstands (Fortsetzen nach einem Neustart); nil = frisch.
    private let resumeSecret: Data?
    private let store: PairingStore
    private let question = MoveQuestion<Bool>()

    private var current: State?
    private var secondary: PairingSecondary?
    private var task: Task<Void, Never>?
    private var stopped = false
    private var core: Messenger?

    /// [dataDirectory]: Ordner der künftigen Datenbank; [configuration]: Nodes, WLAN und Bluetooth wie im Betrieb (die
    /// Datenbank bleibt außen vor).
    public init(dataDirectory: URL, configuration: MessengerConfiguration, secrets: SecretStore, deviceName: String,
                kind: Int = MoveCode.phone, appVersion: String, timeouts: PairTimeouts = PairIncoming.timeouts,
                onChange: @escaping @Sendable () -> Void = {}) {
        self.dataDirectory = dataDirectory
        var config = configuration
        config.databasePath = nil
        self.configuration = config
        self.secrets = secrets
        self.deviceName = PairCode.clean(deviceName)
        self.kind = kind
        self.appVersion = appVersion
        self.timeouts = timeouts
        self.onChange = onChange
        store = PairingStore(dir: dataDirectory.appendingPathComponent(PairIncoming.workName, isDirectory: true))
        if let resume = PairIncoming.resumable(store, secrets: secrets) {
            device = resume.device
            resumeSecret = resume.secret
        } else {
            device = KeyPair.generate()
            resumeSecret = nil
        }
    }

    /// Teilstand, an dem ein Neustart fortsetzen kann: höchstens 48 Stunden alt, mit Geheimnis des Codes und dem passenden
    /// Geräteschlüssel im Schlüsselbund.
    static func resumable(_ store: PairingStore, secrets: SecretStore) -> (device: KeyPair, secret: Data)? {
        guard let meta = store.incoming(), let secret = meta.secret.flatMap({ Data(hex: $0) }), secret.count == PairCode.secretSize,
              let raw = try? secrets.read(PairingArchive.pendingDeviceName), let device = try? KeyPair.fromPrivate(raw),
              meta.device == device.publicKey.hex else { return nil }
        return (device, secret)
    }

    /// Ein Teilstand zum Fortsetzen liegt bereit (für die Einrichtung: gleich wieder den Code zeigen).
    public var resuming: Bool { resumeSecret != nil }

    /// Was von einer abgebrochenen Verknüpfung schon da ist (LinkPartial der App): [have] von [size] Byte vom Konto [accountName].
    public struct Partial: Sendable, Equatable {
        public let accountName: String
        public let have: Int64
        public let size: Int64
    }

    /// Für die Einrichtung (PairingManager.linkPartial der App): ein Teilstand, an dem der nächste Code fortsetzt.
    public static func partial(dataDirectory: URL, secrets: SecretStore) -> Partial? {
        let store = PairingStore(dir: dataDirectory.appendingPathComponent(workName, isDirectory: true))
        guard resumable(store, secrets: secrets) != nil, let meta = store.incoming() else { return nil }
        return Partial(accountName: meta.accountName, have: store.have(meta), size: meta.size)
    }

    public var state: State? { lock.withLock { current } }

    /// Der Übergangs-Kern (Tests verbinden ihn von Hand).
    var messenger: Messenger? { lock.withLock { core } }

    private var stagedDirectory: URL { dataDirectory.appendingPathComponent(PairIncoming.stagedName, isDirectory: true) }

    private func show(_ change: (inout State) -> Void) {
        let changed = lock.withLock { () -> Bool in
            guard var s = current else { return false }
            change(&s)
            current = s
            return true
        }
        if changed { onChange() }
    }

    /// Code zeigen und auf das Hauptgerät warten.
    public func start() {
        let fresh = lock.withLock { () -> Bool in
            guard task == nil else { return false }
            stopped = false
            current = State(code: nil, step: .waiting)
            return true
        }
        guard fresh else { return }
        question.reset()
        onChange()
        let t = Task { [weak self] () -> Void in await self?.run() }
        lock.withLock { task = t }
    }

    private func run() async {
        let m: Messenger
        do {
            m = try Messenger(identity: device, mailboxSecret: Crypto.randomBytes(32), configuration: configuration)
        } catch {
            show { $0.step = .failed(reason: PairProtocol.Reason.failed, fromPeer: false) }
            return
        }
        lock.withLock { core = m }
        await m.setProfileName(deviceName)
        await m.start()
        // Bis zum Neustart als Zweitgerät nichts annehmen: Was das Hauptgerät ab der neuen Liste schickt, wartet dort.
        await m.engine.setHolding(true)
        let code = PairCode(device: device.publicKey, secret: resumeSecret ?? Crypto.randomBytes(PairCode.secretSize), addresses: await m.moveAddresses(),
                            name: deviceName.isEmpty ? "iPhone" : deviceName, kind: kind)
        let s = PairingSecondary(code: code, device: device, linkTo: { m.moveLink($0) }, hooks: Hooks(owner: self), appVersion: appVersion,
                                 timeouts: timeouts) { [weak self] st in self?.show { $0.step = st } }
        let stop = lock.withLock { () -> Bool in
            secondary = s
            current?.code = code
            return stopped
        }
        onChange()
        m.pairings.set(s)
        if stop { s.cancel(keep: false) }
        let watch = m.watchMoveLink(s) { s.peer }
        let result = await s.run()
        watch.cancel()
        m.pairings.set(nil)
        lock.withLock { secondary = nil }
        show { $0.step = result }
        // Übergangs-Kern beenden – fertig gekoppelt übernimmt [finish] bzw. der nächste Start.
        await m.stop()
        lock.withLock { core = nil }
    }

    /// Antwort am neuen Gerät: verknüpfen (true) oder nicht.
    public func accept(_ ok: Bool) {
        question.answer(ok)
    }

    /// Abbrechen: Teilstand und Bereitgestelltes kommen weg.
    public func cancel() {
        let s = lock.withLock { () -> PairingSecondary? in
            stopped = true
            return secondary
        }
        question.close(false)
        s?.cancel(keep: false)
    }

    /// Seite verlassen: abbrechen und den Übergangs-Kern beenden (außer es ist schon gekoppelt).
    public func dismiss() async {
        if case .done = state?.step { return }
        cancel()
        let t = lock.withLock { task }
        await t?.value
        lock.withLock {
            current = nil
            task = nil
        }
        onChange()
    }

    /// Gekoppelt (Schritt „done“): als Zweitgerät nach [databasePath] und [secrets] übernehmen; danach den Kern neu öffnen.
    public func finish(databasePath: String) async throws {
        guard case .done = state?.step else { throw BackupError(.incomplete, "Kopplung nicht abgeschlossen") }
        let t = lock.withLock { task }
        await t?.value
        try PairingArchive.apply(staged: stagedDirectory, databasePath: databasePath, secrets: secrets)
        store.dropIncoming()
    }

    /// Beim Start der App, bevor irgendetwas Datenbank oder Schlüssel öffnet: ein fertig gekoppeltes Gerät übernehmen (true);
    /// Halbfertiges wegräumen.
    @discardableResult
    public static func applyPending(dataDirectory: URL, databasePath: String, secrets: SecretStore) -> Bool {
        let fm = FileManager.default
        let staged = dataDirectory.appendingPathComponent(stagedName, isDirectory: true)
        var applied = false
        if fm.fileExists(atPath: staged.appendingPathComponent(PairingArchive.readyMarker).path) {
            applied = (try? PairingArchive.apply(staged: staged, databasePath: databasePath, secrets: secrets)) != nil
        }
        try? fm.removeItem(at: staged)
        let work = dataDirectory.appendingPathComponent(workName, isDirectory: true)
        // Ein Teilstand, an dem sich fortsetzen lässt, bleibt samt vorläufigem Geräteschlüssel (höchstens 48 Stunden).
        if !applied && resumable(PairingStore(dir: work), secrets: secrets) != nil { return false }
        if !applied { try? secrets.delete(PairingArchive.pendingDeviceName) }
        try? fm.removeItem(at: work)
        return applied
    }

    /// Rückfragen und Ablage des neuen Geräts für [PairingSecondary].
    private final class Hooks: PairingSecondaryHooks, @unchecked Sendable {
        private weak var owner: PairIncoming?

        init(owner: PairIncoming) {
            self.owner = owner
        }

        func partial(account: String, primary: String) -> PairPartial? { owner?.store.partial(account: account, primary: primary) }

        func confirm(accountName: String, account: String, offer: PairOffer) async -> Bool {
            await owner?.question.ask() ?? false
        }

        /// Empfangene Datei, ausgepackt und die Datenbank beim Übernehmen.
        func checkSpace(size: Int64) -> Int? {
            guard let owner, let free = MoveOutgoing.freeSpace(owner.dataDirectory) else { return nil }
            return free < size * 3 + PairIncoming.spaceReserve ? PairProtocol.Reason.noSpace : nil
        }

        func openSink(account: String, primary: String, accountName: String, offer: PairOffer) throws -> PairSink {
            guard let owner, let code = owner.state?.code else { throw PairFailure(PairProtocol.Reason.cancelled) }
            // Die Datei ist an diesen Schlüssel verschlüsselt: im Schlüsselbund, damit ein Neustart fortsetzen kann.
            try owner.secrets.write(PairingArchive.pendingDeviceName, owner.device.privateKey)
            return try owner.store.openSink(account: account, primary: primary, accountName: accountName, offer: offer, code: code)
        }

        // Die Datei bleibt bis zur Freigabe: Fehlt danach nur die Liste, setzt ein neuer Versuch am Ende fort.
        func stage(account: String, primary: String) async -> Int? {
            guard let owner else { return PairProtocol.Reason.cancelled }
            return await PairingArchive.stage(file: owner.store.inFile, device: owner.device, account: account, into: owner.stagedDirectory)
        }

        func finalize(list: VerifiedDeviceList) async -> Int? {
            guard let owner else { return PairProtocol.Reason.cancelled }
            let reason = PairingArchive.finalize(dir: owner.stagedDirectory, list: list, device: owner.device, secrets: owner.secrets)
            if reason == nil { owner.store.dropIncoming() }
            return reason
        }

        func discard(keep: Bool) {
            guard let owner else { return }
            let staged = owner.stagedDirectory
            if !FileManager.default.fileExists(atPath: staged.appendingPathComponent(PairingArchive.readyMarker).path) {
                try? FileManager.default.removeItem(at: staged)
            }
            if !keep { owner.store.dropIncoming() }
        }

        func progress(received: Int64, total: Int64) {}
    }
}
