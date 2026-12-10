import Foundation

/// GapStore über den Messenger (data.OwnGapStore der App) – für den Abgleich mit dem eigenen Gerät [peer].
final class OwnGapStore: GapStore, @unchecked Sendable {
    private weak var messenger: Messenger?
    let peer: String

    init(_ messenger: Messenger, peer: String) {
        self.messenger = messenger
        self.peer = peer
    }

    func entries(from: Int64, to: Int64) async -> [GapEntry] { await messenger?.gapEntries(from: from, to: to) ?? [] }
    func deletedHere(_ ids: [String]) async -> Set<String> { await messenger?.gapDeletedHere(ids) ?? [] }
    func batches(_ ids: [String], full: Bool, text: Bool) async -> [[String]] { await messenger?.gapBatches(ids, full: full, text: text) ?? [] }
    func items(_ ids: [String], full: Bool, text: Bool) async -> [GapItem] { await messenger?.gapItems(ids, full: full, text: text) ?? [] }
    func apply(_ items: [GapItem]) async -> [String] { await messenger?.gapApply(items, from: peer) ?? [] }
    func clocks() async -> [String: Int64] { await messenger?.gapClocks() ?? [:] }
    func events(_ items: [String]) async -> [Data] { await messenger?.gapEvents(items) ?? [] }
    func deleteForMe(_ ids: [String]) async -> Data { await messenger?.gapDeleteForMe(ids) ?? Data() }
    func applyEvents(_ events: [Data]) async { await messenger?.gapApplyEvents(events, from: peer) }
}

/// Verbindung zu einem eigenen Gerät für den Lückenfüller: GAP-Frames über die beste Verbindung; direkt = WLAN bzw. Bluetooth.
final class DeviceGapLink: GapLink, @unchecked Sendable {
    let key: String
    private let engine: MeshEngine
    private let lock = NSLock()
    private var isDirect = false
    var onActivity: (@Sendable () -> Void)?

    init(key: String, engine: MeshEngine) {
        self.key = key
        self.engine = engine
    }

    var direct: Bool {
        get { lock.withLock { isDirect } }
        set { lock.withLock { isDirect = newValue } }
    }

    func send(_ build: @escaping () async -> GapMessage?) async -> Bool {
        onActivity?()
        guard await engine.hasLink(key) else { return false }
        guard let m = await build(), let data = GapProtocol.encodeFitting(m) else { return true }
        let sent = await engine.sendFrame(to: key, Messenger.deviceFrameGap, data)
        onActivity?()
        return sent
    }
}

/// Lückenfüller mit einem eigenen Gerät (GapManager.Session der App): Frames und Rundenbeginn laufen nacheinander; nach
/// [Messenger.gapIdleMs] Stille ist eine Runde vorbei.
final class GapSession: @unchecked Sendable {
    enum Command: Sendable {
        case frame(GapMessage)
        case start(text: Bool)
    }

    let key: String
    let link: DeviceGapLink
    let peer: GapPeer
    private let continuation: AsyncStream<Command>.Continuation
    private let lock = NSLock()
    private var last: Int64 = 0
    private var running = false
    var rounds = 0

    init(key: String, link: DeviceGapLink, peer: GapPeer, engine: MeshEngine, onIdle: @escaping @Sendable (String) async -> Void) {
        self.key = key
        self.link = link
        self.peer = peer
        let (stream, continuation) = AsyncStream<Command>.makeStream()
        self.continuation = continuation
        link.onActivity = { [weak self] in self?.touch(onIdle) }
        Task { [weak self, peer, link] in
            for await command in stream {
                link.direct = await engine.bestLink(to: link.key)?.kind.nearby ?? false
                self?.touch(onIdle)
                switch command {
                case .frame(let m): await peer.receive(m)
                case .start(let text): _ = await peer.start(text: text)
                }
            }
        }
    }

    deinit { continuation.finish() }

    func enqueue(_ command: Command) { continuation.yield(command) }

    var active: Bool { lock.withLock { running } }

    /// Etwas kommt oder geht: Die Runde läuft; ein Wächter meldet die Stille danach.
    private func touch(_ onIdle: @escaping @Sendable (String) async -> Void) {
        let start: Bool = lock.withLock {
            last = Store.now()
            if running { return false }
            running = true
            return true
        }
        guard start else { return }
        let key = self.key
        Task { [weak self] in
            while let self {
                let due = self.lock.withLock { self.last } + Messenger.gapIdleMs
                let wait = due - Store.now()
                if wait <= 0 {
                    self.lock.withLock { self.running = false }
                    await onIdle(key)
                    return
                }
                try? await Task.sleep(nanoseconds: UInt64(wait + 1) * 1_000_000)
            }
        }
    }
}

/// Der Lückenfüller in der App (devices.GapManager): Bei jeder Verbindung zu einem anderen eigenen Gerät – direkt vollständig,
/// über den Mesh-Node nur Text – prüft es nach kurzer Wartezeit, ob eine Runde fällig ist (GapRules.due): die erste nach dem
/// Koppeln sofort, danach höchstens alle paar Stunden; von Hand jederzeit („Abgleich jetzt“). Frames anderer als eigener
/// Geräte verwirft es.
extension Messenger {
    static let gapIdleMs: Int64 = 20_000
    static let gapCheckMs: Int64 = 30 * 60_000

    /// Beim Start: gelegentlich prüfen, ob mit einem verbundenen eigenen Gerät wieder eine Runde fällig ist.
    func startGapChecks() {
        guard devices.gapCheck == nil else { return }
        devices.gapCheck = Task { [weak self] in
            while !Task.isCancelled {
                try? await Task.sleep(nanoseconds: UInt64(Messenger.gapCheckMs) * 1_000_000)
                guard let self else { return }
                for d in await self.otherOwnDevices() { await self.gapMaybeStart(d.key) }
            }
        }
    }

    func gapSession(_ key: String) -> GapSession {
        if let s = devices.gapSessions[key] { return s }
        let link = DeviceGapLink(key: key, engine: engine)
        let peer = GapPeer(peer: key, self: myDevice, store: OwnGapStore(self, peer: key), link: link)
        let s = GapSession(key: key, link: link, peer: peer, engine: engine) { [weak self] key in await self?.gapRoundFinished(key) }
        devices.gapSessions[key] = s
        return s
    }

    /// GAP-Frame eines eigenen Geräts.
    func gapFrame(from key: String, body: Data) async {
        guard isOwnDevice(key), let m = GapProtocol.decode(body) else { return }
        gapSession(key).enqueue(.frame(m))
    }

    /// Verbindungen geändert: neu verbundene eigene Geräte nach kurzer Wartezeit prüfen (zuerst kommen die Umschläge).
    func gapPeersChanged(_ keys: Set<String>) {
        for key in keys where isOwnDevice(key) && devices.gapScheduled[key] == nil {
            devices.gapScheduled[key] = Task { [weak self] in
                try? await Task.sleep(nanoseconds: UInt64(GapRules.startDelayMs) * 1_000_000)
                guard !Task.isCancelled, let self else { return }
                await self.gapScheduledDone(key)
                await self.gapMaybeStart(key)
            }
        }
        for key in devices.gapScheduled.keys where !keys.contains(key) {
            devices.gapScheduled[key]?.cancel()
            devices.gapScheduled[key] = nil
        }
    }

    private func gapScheduledDone(_ key: String) { devices.gapScheduled[key] = nil }

    /// Fällige Runde mit [key] beginnen (GapRules.due); gemerkt wird gleich, auch wenn sie scheitert.
    func gapMaybeStart(_ key: String) async {
        guard isOwnDevice(key), await engine.hasLink(key) else { return }
        let s = gapSession(key)
        guard !s.active, !s.peer.waiting else { return }
        let direct = await engine.bestLink(to: key)?.kind.nearby ?? false
        let note = gapNotes()[key]
        let pairedAt = otherOwnDevices().first { $0.key == key }?.addedAt ?? 0
        guard GapRules.due(now: Store.now(), lastFull: note?.full ?? 0, lastText: note?.text ?? 0, pairedAt: pairedAt, direct: direct) else { return }
        setGapNote(key, text: !direct)
        s.rounds = 0
        gapStart(s, text: !direct)
    }

    /// „Abgleich jetzt“ (Verknüpfte Geräte): mit dem verbundenen eigenen Gerät [key] gleich eine Runde. false = geht gerade nicht
    /// (nicht verbunden, kein eigenes Gerät, läuft schon).
    public func syncOwnDeviceNow(_ key: String) async -> Bool {
        guard isOwnDevice(key), await engine.hasLink(key) else { return false }
        let s = gapSession(key)
        guard !s.active, !s.peer.waiting else { return false }
        let direct = await engine.bestLink(to: key)?.kind.nearby ?? false
        setGapNote(key, text: !direct)
        s.rounds = 0
        gapStart(s, text: !direct)
        return true
    }

    private func gapStart(_ s: GapSession, text: Bool) {
        log.info("Lückenfüller mit \(String(s.key.prefix(8)), privacy: .public): Runde \(text ? "nur Text (Mesh-Node)" : "vollständig", privacy: .public)")
        s.enqueue(.start(text: text))
    }

    /// Stille nach einer Runde: gedeckelt → gleich die nächste (höchstens GapRules.maxRounds in Folge).
    func gapRoundFinished(_ key: String) async {
        guard let s = devices.gapSessions[key] else { return }
        let stats = s.peer.stats
        log.info("Lückenfüller mit \(String(key.prefix(8)), privacy: .public) fertig: \(stats.received) übernommen, \(stats.delivered) geliefert, \(stats.events) Ereignisse")
        if s.peer.more, s.rounds < GapRules.maxRounds, isOwnDevice(key), await engine.hasLink(key) {
            s.rounds += 1
            gapStart(s, text: !s.link.direct)
        } else {
            s.rounds = 0
        }
    }

    // ---------------------------------------------------------------- Notizen je Gerät

    struct GapNote: Codable, Equatable {
        var full: Int64 = 0
        var text: Int64 = 0
    }

    func gapNotes() -> [String: GapNote] {
        guard let raw = store.setting("devices.gap"), let notes = try? JSONDecoder().decode([String: GapNote].self, from: Data(raw.utf8)) else { return [:] }
        return notes
    }

    private func setGapNote(_ key: String, text: Bool) {
        var notes = gapNotes().filter { k, _ in isOwnDevice(k) }
        var n = notes[key] ?? GapNote()
        if text { n.text = Store.now() } else { n.full = Store.now() }
        notes[key] = n
        if let data = try? JSONEncoder().encode(notes) { store.setSetting("devices.gap", String(decoding: data, as: UTF8.self)) }
    }

    /// Letzter Abgleich mit [key] (vollständig bzw. nur Text); 0 = noch keiner.
    public func lastGapRound(_ key: String) -> Int64 {
        let n = gapNotes()[key]
        return max(n?.full ?? 0, n?.text ?? 0)
    }
}
