import Foundation

/// Konto umziehen am neuen Handy (MoveManager.incoming der App), bei der Einrichtung: einen eigenen Kern mit frischem
/// Geräteschlüssel starten (nur im Speicher, ohne Mesh-Node – WLAN und Bluetooth), Code und Zahl zeigen, die Kontodatei empfangen
/// und vorbereiten. Ist das alte Handy fertig, übernimmt [finish] das Konto (Datenbank, Medien, Schlüssel); die App lädt dann
/// neu und zeigt „Konto umgezogen“ ([Messenger.takeMoveNotice]). Endet die App nach dem Vorbereiten vorher, übernimmt der nächste
/// Start ([applyPending]) – wie das Wiederherstellen beim Neustart der App.
///
/// Einen Hotspot kann ein iPhone nicht öffnen (keine API dafür) – der Code nennt nur Adressen im WLAN; Bluetooth findet sich
/// von selbst.
public final class MoveIncoming: @unchecked Sendable {
    /// Merker in der übernommenen Datenbank: nach dem Start einmal „Konto umgezogen“ zeigen.
    public static let noticeSetting = "move.moved"
    /// Vorbereitetes Konto (AccountBackup.stage) neben der Datenbank; mit [readyMarker] vollständig.
    static let stagedName = "move-staged"
    static let readyMarker = "ready"
    /// Ordner der Umzugsdateien (am alten Handy out.meshup, hier der empfangene Teil).
    static let workName = "move"
    static let spaceReserve: Int64 = 64 * 1024 * 1024

    /// Neues Handy: Rückfrage und Bau der Datei am alten (mit allen Medien) dürfen dauern.
    public static let timeouts = PairTimeouts(info: 30, confirm: 45 * 60, finish: 60)

    /// Stand am neuen Handy; [code] fehlt, solange der Kern startet. [fromAndroid] = das alte Handy ist ein Android-Handy
    /// (HELLO.app ohne „ios-“) – was dann mitkommt und was nicht: [AndroidMoveImport], RoomCoverage.
    public struct State: Sendable, Equatable {
        public var code: MoveCode?
        public var step: MoveReceiverState
        public var fromAndroid = false
    }

    private let dataDirectory: URL
    private let configuration: MessengerConfiguration
    private let deviceName: String
    private let kind: Int
    private let appVersion: String
    private let timeouts: PairTimeouts
    private let onChange: @Sendable () -> Void
    private let lock = NSLock()
    /// Geräteschlüssel dieses Umzugs – nur im Speicher: Die Kontodatei ist an ihn verschlüsselt.
    private let device = KeyPair.generate()
    private let store: PairingStore
    private let acceptQuestion = MoveQuestion<Bool>()

    private var current: State?
    private var receiver: MoveReceiver?
    private var task: Task<Void, Never>?
    private var stopped = false
    private var core: Messenger?

    /// [dataDirectory]: Ordner der künftigen Datenbank (AppGroup.dataDirectory der App).
    public convenience init(dataDirectory: URL, lanEnabled: Bool = true, bluetoothEnabled: Bool = false, deviceName: String,
                            kind: Int = MoveCode.phone, appVersion: String, onChange: @escaping @Sendable () -> Void = {}) {
        var config = MessengerConfiguration(databasePath: nil, nodes: [], lanEnabled: lanEnabled)
        config.bluetoothEnabled = bluetoothEnabled
        self.init(dataDirectory: dataDirectory, configuration: config, deviceName: deviceName, kind: kind, appVersion: appVersion,
                  timeouts: MoveIncoming.timeouts, onChange: onChange)
    }

    init(dataDirectory: URL, configuration: MessengerConfiguration, deviceName: String, kind: Int, appVersion: String,
         timeouts: PairTimeouts, onChange: @escaping @Sendable () -> Void = {}) {
        self.dataDirectory = dataDirectory
        var config = configuration
        // Ohne Datenbank und ohne Node: Nichts von diesem Übergangs-Kern bleibt, und der Node sieht ihn nie.
        config.databasePath = nil
        config.nodes = []
        self.configuration = config
        self.deviceName = MoveCode.clean(deviceName)
        self.kind = kind
        self.appVersion = appVersion
        self.timeouts = timeouts
        self.onChange = onChange
        store = PairingStore(dir: dataDirectory.appendingPathComponent(MoveIncoming.workName, isDirectory: true))
    }

    public var state: State? { lock.withLock { current } }

    /// Der Übergangs-Kern (Tests verbinden ihn von Hand).
    var messenger: Messenger? { lock.withLock { core } }

    private var stagedDirectory: URL { dataDirectory.appendingPathComponent(MoveIncoming.stagedName, isDirectory: true) }

    private func show(_ change: (inout State) -> Void) {
        let changed = lock.withLock { () -> Bool in
            guard var s = current else { return false }
            change(&s)
            current = s
            return true
        }
        if changed { onChange() }
    }

    /// Code zeigen und auf das alte Handy warten.
    public func start() {
        let fresh = lock.withLock { () -> Bool in
            guard task == nil else { return false }
            stopped = false
            current = State(code: nil, step: .waiting)
            return true
        }
        guard fresh else { return }
        acceptQuestion.reset()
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
        let code = MoveCode(device: device.publicKey, secret: Crypto.randomBytes(MoveCode.secretSize), addresses: await m.moveAddresses(),
                            name: deviceName, kind: kind)
        let r = MoveReceiver(code: code, linkTo: { m.moveLink($0) }, hooks: ReceiverHooks(owner: self), appVersion: appVersion,
                             timeouts: timeouts) { [weak self] st in self?.receiverChanged(st) }
        let stop = lock.withLock { () -> Bool in
            receiver = r
            current?.code = code
            return stopped
        }
        onChange()
        m.moves.setReceiver(r)
        // Ein altes Handy sucht (Weg per Zahl): melden, solange hier gewartet wird.
        m.moves.setHereReply((code.name, code.kind))
        if stop { r.cancel(keep: false) }
        let watch = m.watchMoveLink(r) { r.peer }
        let result = await r.run()
        watch.cancel()
        m.moves.setReceiver(nil)
        m.moves.setHereReply(nil)
        lock.withLock { receiver = nil }
        show { $0.step = result }
        if case .done = result { return }
        // Nicht übernommen: Übergangs-Kern beenden.
        await m.stop()
        lock.withLock { core = nil }
    }

    private func receiverChanged(_ st: MoveReceiverState) {
        let r = lock.withLock { receiver }
        switch st {
        case .waiting, .interrupted:
            if let code = state?.code { lock.withLock { core }?.moves.setHereReply((code.name, code.kind)) }
        default:
            lock.withLock { core }?.moves.setHereReply(nil)
        }
        let app = r?.peerApp ?? ""
        show { s in
            s.step = st
            switch st {
            case .waiting: s.fromAndroid = false
            case .number, .connected, .confirm: s.fromAndroid = !app.isEmpty && !app.hasPrefix("ios-")
            default: break
            }
        }
    }

    /// Antwort am neuen Handy: Konto übernehmen (true) oder nicht.
    public func accept(_ ok: Bool) {
        acceptQuestion.answer(ok)
    }

    /// Abbrechen (nur bis vorbereitet ist – danach entscheidet das alte Handy).
    public func cancel() {
        let r = lock.withLock { () -> MoveReceiver? in
            stopped = true
            return receiver
        }
        acceptQuestion.close(false)
        r?.cancel(keep: false)
    }

    /// Seite verlassen: abbrechen und den Übergangs-Kern beenden (außer das Konto ist schon da).
    public func dismiss() async {
        if let step = state?.step {
            if case .done = step { return }
            if case .finishing = step { return }
        }
        cancel()
        await task?.value
        lock.withLock {
            current = nil
            task = nil
        }
        onChange()
    }

    /// Übernommen (Schritt „done“): Übergangs-Kern beenden und das vorbereitete Konto nach [databasePath] und [secrets] tauschen.
    /// Danach den richtigen Kern neu öffnen.
    public func finish(databasePath: String, secrets: SecretStore) async throws {
        guard case .done = state?.step else { throw BackupError(.incomplete, "Umzug nicht abgeschlossen") }
        if let m = lock.withLock({ core }) {
            await m.stop()
            lock.withLock { core = nil }
        }
        try MoveIncoming.apply(dataDirectory: dataDirectory, databasePath: databasePath, secrets: secrets)
    }

    /// Beim Start der App, bevor irgendetwas Datenbank oder Schlüssel öffnet: ein vorbereitetes Konto übernehmen (true) –
    /// Halbfertiges und Umzugsdateien wegräumen (ein Umzug übersteht keinen Neustart). Hier endet auch ein Tausch, den das Beenden der
    /// App abriss (Umzug wie Backup, [AccountSwap]).
    ///
    /// Scheitert der Tausch, bleibt das Vorbereitete für den nächsten Start liegen: Das alte Handy hat sich schon zurückgesetzt. Erst
    /// wenn hier inzwischen ein anderes Konto eingerichtet ist, gilt es nicht mehr.
    @discardableResult
    public static func applyPending(dataDirectory: URL, databasePath: String, secrets: SecretStore) -> Bool {
        let fm = FileManager.default
        let staged = dataDirectory.appendingPathComponent(stagedName, isDirectory: true)
        AccountSwap(databasePath: databasePath, staged: staged).recover(secrets: secrets)
        AccountBackup.sweepWork()
        var applied = false, keep = false
        // Ohne ihre Datenbank ist sie schon übernommen; dann ist nur aufzuräumen.
        if fm.fileExists(atPath: staged.appendingPathComponent(readyMarker).path),
           fm.fileExists(atPath: staged.appendingPathComponent(AccountSwap.stagedDatabase).path), !replacedSince(staged, secrets: secrets) {
            applied = (try? apply(dataDirectory: dataDirectory, databasePath: databasePath, secrets: secrets)) != nil
            keep = !applied
        }
        if !keep { try? fm.removeItem(at: staged) }
        try? fm.removeItem(at: dataDirectory.appendingPathComponent(workName, isDirectory: true))
        return applied
    }

    static func apply(dataDirectory: URL, databasePath: String, secrets: SecretStore) throws {
        let staged = dataDirectory.appendingPathComponent(stagedName, isDirectory: true)
        guard FileManager.default.fileExists(atPath: staged.appendingPathComponent(readyMarker).path) else {
            throw BackupError(.incomplete, "Nichts vorbereitet")
        }
        do {
            try AccountBackup.apply(staged: staged, databasePath: databasePath, secrets: secrets, notice: noticeSetting)
        } catch {
            noteFailure(staged, secrets: secrets)
            throw error
        }
        try? FileManager.default.removeItem(at: staged)
        PairingStore(dir: dataDirectory.appendingPathComponent(workName, isDirectory: true)).dropIncoming()
    }

    /// Welches Konto dieses Gerät beim ersten gescheiterten Tausch hatte (öffentliche Schlüssel; leer = keins).
    private static let failedMarker = "failed"

    private static func currentAccount(_ secrets: SecretStore) -> String? {
        let identities = IdentityStore(secrets: secrets)
        guard let own = try? identities.load().map(\.publicKey.hex) ?? "", let second = try? identities.loadSecondary().map({ $0.account + $0.device.publicKey.hex }) ?? "" else { return nil }
        return own + second
    }

    private static func noteFailure(_ staged: URL, secrets: SecretStore) {
        let marker = staged.appendingPathComponent(failedMarker)
        guard !FileManager.default.fileExists(atPath: marker.path), let account = currentAccount(secrets) else { return }
        try? Data(account.utf8).write(to: marker, options: .atomic)
    }

    /// Ist seit dem gescheiterten Tausch hier ein anderes Konto eingerichtet? Dann darf das Vorbereitete es nicht ersetzen. (Lässt sich der
    /// Schlüsselbund gerade nicht lesen, ist das offen – also nein.)
    private static func replacedSince(_ staged: URL, secrets: SecretStore) -> Bool {
        guard let before = try? String(contentsOf: staged.appendingPathComponent(failedMarker), encoding: .utf8), let now = currentAccount(secrets) else { return false }
        return before != now
    }

    /// Empfangene Datei mit dem Geräteschlüssel öffnen und neben der Datenbank vorbereiten; nil = gut, sonst Grund. Derselbe Weg
    /// wie ein Backup ([AccountBackup.stage]) – die Datei eines Android-Handys übernimmt dabei [AndroidMoveImport].
    private func stage(account: String) async -> Int? {
        let dir = stagedDirectory
        let fm = FileManager.default
        do {
            let handle = try FileHandle(forReadingFrom: store.inFile)
            defer { try? handle.close() }
            let plain = try BackupFormat.open { n in try handle.read(upToCount: n) ?? Data() }.decrypt(privateKey: device.privateKey)
            let restored = try await AccountBackup.stage(plain: plain, into: dir)
            guard restored.manifest.publicKey == account else {
                try? fm.removeItem(at: dir)
                return MoveProtocol.otherAccount
            }
            try Data([1]).write(to: dir.appendingPathComponent(MoveIncoming.readyMarker), options: .atomic)
            // Ausgepackt liegt alles im Bereitstellungsordner – die Datei braucht es nicht mehr.
            store.dropIncoming()
            return nil
        } catch let e as BackupError {
            try? fm.removeItem(at: dir)
            switch e.reason {
            case .newerVersion, .newerDatabase: return PairProtocol.Reason.newerVersion
            case .noSpace: return PairProtocol.Reason.noSpace
            default: return PairProtocol.Reason.failed
            }
        } catch {
            // Sonst übernähme der nächste Start ein Konto, das dem alten Handy als gescheitert gemeldet ist.
            try? fm.removeItem(at: dir)
            let ns = error as NSError
            if ns.domain == NSCocoaErrorDomain && ns.code == NSFileWriteOutOfSpaceError { return PairProtocol.Reason.noSpace }
            return PairProtocol.Reason.failed
        }
    }

    /// Rückfragen und Ablage des neuen Handys für [MoveReceiver].
    private final class ReceiverHooks: MoveReceiverHooks, @unchecked Sendable {
        private weak var owner: MoveIncoming?

        init(owner: MoveIncoming) {
            self.owner = owner
        }

        func partial(account: String) -> PairPartial? { owner?.store.partial(account: account, primary: account) }

        func confirm(accountName: String, from: String, offer: PairOffer, options: MoveOptions) async -> Bool {
            await owner?.acceptQuestion.ask() ?? false
        }

        /// Empfangene Datei und ausgepackt noch einmal – bis der Tausch erledigt ist.
        func checkSpace(size: Int64) -> Int? {
            guard let owner, let free = MoveOutgoing.freeSpace(owner.dataDirectory) else { return nil }
            return free < size * 2 + MoveIncoming.spaceReserve ? PairProtocol.Reason.noSpace : nil
        }

        func openSink(account: String, accountName: String, offer: PairOffer) throws -> PairSink {
            guard let owner else { throw PairFailure(PairProtocol.Reason.cancelled) }
            return try owner.store.openSink(account: account, primary: account, accountName: accountName, offer: offer)
        }

        func stage(account: String) async -> Int? {
            guard let owner else { return PairProtocol.Reason.cancelled }
            return await owner.stage(account: account)
        }

        func unstage() {
            guard let owner else { return }
            try? FileManager.default.removeItem(at: owner.stagedDirectory)
            owner.store.dropIncoming()
        }

        func discard(keep: Bool) {
            if !keep { owner?.store.dropIncoming() }
        }

        func progress(received: Int64, total: Int64) {}
    }
}
