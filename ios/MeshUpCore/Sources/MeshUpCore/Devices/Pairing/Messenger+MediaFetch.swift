import Foundation

/// Fotos und Sprachnachrichten in voller Größe zwischen eigenen Geräten (PairingManager.fetchFullMedia/serve der App, Mehrgeräte
/// Phase 5a/5b): Ein Zweitgerät, das beim Koppeln nur „Texte und Vorschaubilder“ bekam, lädt sie vom Hauptgerät nach
/// ([FullMediaFetch], [MediaFetch]); jedes eigene Gerät mit den Dateien beantwortet FETCH ([MediaServe]) – nur über eine direkte
/// Verbindung (WLAN, Bluetooth), nie über den Mesh-Node.
extension Messenger {
    /// Arbeitsordner für Nachlade-Dateien (cacheDir/pairing-fetch der App), je Kern getrennt.
    nonisolated var pairFetchDirectory: URL {
        FileManager.default.temporaryDirectory.appendingPathComponent("pairing-fetch-\(identity.publicKey.hex.prefix(16))", isDirectory: true)
    }

    /// Frame eines eigenen Geräts für ein Nachladen (aus [moveFrame]): Teil eines laufenden Nachladens mit diesem Gerät bzw. ein
    /// neues FETCH. true = erledigt; sonst geht er an eine laufende Kopplung.
    func fetchFrame(from key: String, _ event: PairEvent) async -> Bool {
        if let running = pairings.fetch(key) {
            running.deliver(event)
            return true
        }
        guard case .message(_, let m) = event, m.t == PairProtocol.Kind.fetch else { return false }
        await serveFetch(key, m)
        return true
    }

    /// Ein eigenes Gerät lädt Fotos und Sprachnachrichten in voller Größe nach (serve der App) – nur über WLAN oder Bluetooth.
    private func serveFetch(_ peer: String, _ request: PairMessage) async {
        let link = moveLink(peer)
        let direct = await link.isDirect()
        guard isOwnDevice(peer), direct else {
            log.info("Nachladen für \(String(peer.prefix(8)), privacy: .public) abgelehnt")
            _ = await link.send(PairMessage.cancel(direct ? PairProtocol.Reason.failed : PairProtocol.Reason.relayOnly))
            return
        }
        let file = pairFetchDirectory.appendingPathComponent("\(peer.prefix(16)).meshup")
        let serving = MediaServe(peer: peer, link: link, request: request, hooks: ServeHooks(messenger: self, peer: peer, file: file))
        guard pairings.addFetch(peer, serving) else { return }
        let watch = watchMoveLink(serving) { peer }
        Task {
            _ = await serving.run()
            watch.cancel()
            self.pairings.removeFetch(peer, serving)
            try? FileManager.default.removeItem(at: file)
        }
    }

    /// Datei bauen und freigeben am liefernden Gerät.
    private final class ServeHooks: MediaServeHooks, @unchecked Sendable {
        private let messenger: Messenger
        private let peer: String
        private let file: URL

        init(messenger: Messenger, peer: String, file: URL) {
            self.messenger = messenger
            self.peer = peer
            self.file = file
        }

        func prepare(_ ids: [String]) async throws -> PairArchive? {
            guard let device = Data(hex: peer) else { return nil }
            let m = messenger
            let count = try PairingMedia.export(store: m.store, device: device, target: file, ids: ids) { m.isPseudonymChat($0) }
            m.log.info("Nachladen für \(String(self.peer.prefix(8)), privacy: .public): \(count) von \(ids.count)")
            guard count > 0 else { return nil }
            return try FileArchive(file, snapshot: Crypto.randomBytes(PairProtocol.snapshotSize), createdAt: Store.now())
        }

        func release(_ archive: PairArchive) {
            archive.close()
            try? FileManager.default.removeItem(at: file)
        }
    }

    // ---------------------------------------------------------------- anfragendes Gerät

    /// Was hier in voller Größe fehlt (missingFullMedia der App): Fotos nur als Vorschau, Sprachnachrichten ohne Ton – ohne, was
    /// das Hauptgerät zuletzt selbst nicht hatte ([UnavailableMedia]) – dazu als Original gesendete Fotos, die noch laden.
    public func missingFullMedia() -> Int {
        guard !isPrimary else { return 0 }
        let now = Store.now()
        store.prunePairUnavailable(now: now)
        return store.pairMissingCount(device: primaryDevice(), now: now) + store.incompletePairImages().count
    }

    /// Ist das Hauptgerät gerade direkt (WLAN, Bluetooth) verbunden? Nur dann geht das Nachladen.
    public func primaryDirectlyLinked() async -> Bool {
        guard !isPrimary, let primary = primaryDevice() else { return false }
        return await engine.transport(to: primary)?.nearby == true
    }

    /// Eine Runde vorbereiten (runFetch der App): Hauptgerät und was bei ihm anzufragen ist (leer = nichts mehr); nil = kein
    /// Hauptgerät bekannt.
    func fetchRound() async -> (primary: String, ids: [Store.PairMissing])? {
        guard !isPrimary, let primary = primaryDevice() else { return nil }
        return (primary, store.pairMissing(device: primary, now: Store.now(), limit: PairProtocol.fetchMax))
    }

    /// Als Original gesendete Fotos (P2P-Dateien): wie jede Datei von einem verbundenen Gerät laden, das sie hat.
    func startIncompletePairImages() async {
        let ids = store.incompletePairImages()
        guard !ids.isEmpty else { return }
        for id in ids { await files.startDownload(id) }
        await refreshWanted()
    }

    /// Nachlade-Datei [file] übernehmen und die Chats auffrischen; liefert, wie viele Nachrichten etwas bekamen.
    func applyFetchedMedia(_ file: URL) throws -> Int {
        let applied = try PairingMedia.apply(file, privateKey: identity.privateKey, store: store)
        for chat in Set(applied.map(\.chat)) { emit(.changed(chat: chat)) }
        return applied.count
    }
}

/// Zweitgerät: „Fotos in voller Größe laden“ (PairingManager.fetchFullMedia der App) – in Runden zu höchstens
/// [PairProtocol.fetchMax] Nachrichten vom Hauptgerät, nur solange es direkt (WLAN, Bluetooth) verbunden ist. Was das Hauptgerät
/// selbst nicht hat, merkt es sich ([UnavailableMedia]) und fragt es erst nach [UnavailableMedia.retryMs] bzw. bei einem anderen
/// Gerät wieder an. Abbrechen beendet die laufende Runde; was schon übernommen ist, bleibt.
public final class FullMediaFetch: @unchecked Sendable {
    /// [received]/[total] = laufende Runde, [applied] = Nachrichten, die ihr Foto bzw. ihre Sprachnachricht bekommen haben,
    /// [reason] = fehlgeschlagen ([PairProtocol.Reason] bzw. [PairOutgoing.unreachable]).
    public struct State: Sendable, Equatable {
        public var running: Bool
        public var received: Int64 = 0
        public var total: Int64 = 0
        public var applied = 0
        public var reason = 0
    }

    private let messenger: Messenger
    private let timeouts: PairTimeouts
    private let onChange: @Sendable () -> Void
    private let lock = NSLock()
    private var current: State?
    private var task: Task<Void, Never>?
    private var session: MediaFetch?
    private var stopped = false

    public init(messenger: Messenger, timeouts: PairTimeouts = PairTimeouts(), onChange: @escaping @Sendable () -> Void = {}) {
        self.messenger = messenger
        self.timeouts = timeouts
        self.onChange = onChange
    }

    /// nil = noch nicht gestartet.
    public var state: State? { lock.withLock { current } }

    public var running: Bool { lock.withLock { task != nil } }

    private func show(_ s: State) {
        lock.withLock { current = s }
        onChange()
    }

    /// Nachladen beginnen (läuft schon eines, nichts).
    public func start() {
        let fresh = lock.withLock { () -> Bool in
            guard task == nil else { return false }
            stopped = false
            current = State(running: true)
            return true
        }
        guard fresh else { return }
        onChange()
        let t = Task { [weak self] () -> Void in
            guard let self else { return }
            let result = await self.run()
            self.lock.withLock {
                self.current = result
                self.task = nil
            }
            self.onChange()
        }
        lock.withLock { if current?.running == true { task = t } }
    }

    /// Abbrechen: die laufende Runde endet mit CANCELLED (das Hauptgerät bekommt CANCEL).
    public func cancel() {
        let s = lock.withLock { () -> MediaFetch? in
            stopped = true
            return session
        }
        s?.cancel()
    }

    /// Bis das Nachladen endet (Tests).
    public func wait() async {
        let t = lock.withLock { task }
        await t?.value
    }

    private func run() async -> State {
        let m = messenger
        await m.startIncompletePairImages()
        var applied = 0
        let file = m.pairFetchDirectory.appendingPathComponent("in.meshup")
        while true {
            if lock.withLock({ stopped }) { return State(running: false, applied: applied, reason: PairProtocol.Reason.cancelled) }
            guard let (primary, missing) = await m.fetchRound() else {
                return State(running: false, applied: applied, reason: PairProtocol.Reason.failed)
            }
            switch await m.engine.transport(to: primary) {
            case nil: return State(running: false, applied: applied, reason: PairOutgoing.unreachable)
            case .some(let t) where !t.nearby: return State(running: false, applied: applied, reason: PairProtocol.Reason.relayOnly)
            default: break
            }
            if missing.isEmpty { return State(running: false, applied: applied) }
            let hooks = FetchHooks(owner: self, messenger: m, file: file, applied: applied)
            let fetch = MediaFetch(peer: primary, link: m.moveLink(primary), ids: missing.map(\.id), hooks: hooks, timeouts: timeouts)
            guard m.pairings.addFetch(primary, fetch) else {
                return State(running: false, applied: applied, reason: PairProtocol.Reason.failed)
            }
            let cancelled = lock.withLock { () -> Bool in
                session = fetch
                return stopped
            }
            if cancelled { fetch.cancel() }
            let watch = m.watchMoveLink(fetch) { primary }
            let result = await fetch.run()
            watch.cancel()
            m.pairings.removeFetch(primary, fetch)
            lock.withLock { session = nil }
            switch result {
            case .done(let n):
                applied += n
                m.log.info("Nachgeladen: \(n) von \(missing.count)")
                // Was das Hauptgerät nicht hatte, nicht noch einmal anfragen – auch nach einem Neustart nicht (Phase 5b).
                let still = missing.filter { m.store.isPairMissing(chat: $0.chat, id: $0.id) }
                if !still.isEmpty { m.store.notePairUnavailable(still, device: primary, at: Store.now()) }
            case .failed(let reason, _):
                return State(running: false, applied: applied, reason: reason)
            default:
                return State(running: false, applied: applied, reason: PairProtocol.Reason.failed)
            }
        }
    }

    /// Ablage und Übernahme einer Runde.
    private final class FetchHooks: MediaFetchHooks, @unchecked Sendable {
        private weak var owner: FullMediaFetch?
        private let messenger: Messenger
        private let file: URL
        private let applied: Int

        init(owner: FullMediaFetch, messenger: Messenger, file: URL, applied: Int) {
            self.owner = owner
            self.messenger = messenger
            self.file = file
            self.applied = applied
        }

        func openSink(_ offer: PairOffer) throws -> PairSink {
            try? FileManager.default.removeItem(at: file)
            return try FileSink(file, start: 0)
        }

        func apply() async throws -> Int { try await messenger.applyFetchedMedia(file) }

        func discard() { try? FileManager.default.removeItem(at: file) }

        func progress(received: Int64, total: Int64) {
            owner?.show(State(running: true, received: received, total: total, applied: applied))
        }
    }
}
