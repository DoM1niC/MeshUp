import CryptoKit
import Foundation

/// Ein Abbruch mit Grund ([PairProtocol.Reason]); [fromPeer] = die Gegenseite hat abgebrochen.
public struct PairFailure: Error, Equatable, Sendable {
    public let reason: Int
    public let fromPeer: Bool

    public init(_ reason: Int, fromPeer: Bool = false) {
        self.reason = reason
        self.fromPeer = fromPeer
    }
}

/// Was eine Übertragung von der Verbindung braucht: Nachrichten und Datenstücke an das Gegenüber.
public protocol PairLink: Sendable {
    /// false = keine Verbindung (mehr).
    func send(_ message: PairMessage) async -> Bool
    func sendData(offset: Int64, bytes: Data) async -> Bool
    /// Direkt verbunden (WLAN, Bluetooth); false = nur über einen Tunnel des Mesh-Nodes.
    func isDirect() async -> Bool
}

/// Ereignisse aus der Verbindung, in der Reihenfolge ihres Eintreffens.
public enum PairEvent: Sendable {
    case message(peer: String, PairMessage)
    case data(peer: String, offset: Int64, bytes: Data)
    case down(peer: String)

    public var peer: String {
        switch self {
        case .message(let peer, _), .data(let peer, _, _), .down(let peer): return peer
        }
    }
}

/// Zeitlimits (Sekunden) – in Tests kürzer (PairTimeouts der App).
public struct PairTimeouts: Sendable {
    /// Antwort auf HELLO (das Gegenüber prüft und antwortet sofort).
    public var info: TimeInterval = 30
    /// Der Nutzer am anderen Gerät bestätigt; die Datei wird gebaut.
    public var confirm: TimeInterval = 600
    /// So lange ohne Fortschritt beim Übertragen, dann Abbruch.
    public var stall: TimeInterval = 60
    /// Ohne Bestätigung so lange, dann ab der letzten bestätigten Stelle neu senden.
    public var resend: TimeInterval = 10
    /// Entschlüsseln und Vorbereiten einer großen Datenbank.
    public var stage: TimeInterval = 600
    public var finish: TimeInterval = 60
    /// Nur noch über den Mesh-Node verbunden: so lange auf WLAN oder Bluetooth warten.
    public var direct: TimeInterval = 45

    public init(info: TimeInterval = 30, confirm: TimeInterval = 600, stall: TimeInterval = 60, resend: TimeInterval = 10,
                stage: TimeInterval = 600, finish: TimeInterval = 60, direct: TimeInterval = 45) {
        self.info = info
        self.confirm = confirm
        self.stall = stall
        self.resend = resend
        self.stage = stage
        self.finish = finish
        self.direct = direct
    }
}

/// Datei zum Senden: ein Schnappschuss mit Kennung und Prüfsummen je Block.
public protocol PairArchive: AnyObject, Sendable {
    var size: Int64 { get }
    /// Kennung des Schnappschusses ([PairProtocol.snapshotSize] Byte) – jeder neu gebaute bekommt eine neue.
    var snapshot: Data { get }
    /// Zeitpunkt des Schnappschusses (ms).
    var createdAt: Int64 { get }
    var blocks: PairBlocks { get }
    /// Liest ab [offset] höchstens [count] Bytes (leer erst am Ende).
    func read(offset: Int64, count: Int) throws -> Data
    func close()
}

/// Empfangener Teil einer Datei.
public protocol PairSink: AnyObject {
    /// Hier geht es weiter: Ende der geprüften Blöcke eines Teilstands desselben Schnappschusses, sonst 0.
    var start: Int64 { get }
    func write(_ bytes: Data) throws
    /// Bis [offset] geprüft: Gepuffertes ans System, damit es ein Beenden der App übersteht.
    func commit(_ offset: Int64) throws
    /// Ab [offset] verwerfen (der Block dort passte nicht zu seiner Prüfsumme).
    func rewind(_ offset: Int64) throws
    func close()
}

/// Warteschlange der Ereignisse: Die Verbindung legt ab (blockiert nie), genau ein Ablauf liest – mit Zeitlimit.
final class PairEventQueue: @unchecked Sendable {
    private let lock = NSLock()
    private var items = [PairEvent]()
    private var head = 0
    /// Wartende Nachrichten und Datenstücke (ohne Down).
    private var queued = 0
    private var waiter: CheckedContinuation<PairEvent?, Never>?
    private var waiterId = 0
    private var timer: Task<Void, Never>?

    /// false = verworfen (mehr als [limit] warten schon).
    @discardableResult
    func push(_ event: PairEvent, limit: Int? = nil) -> Bool {
        lock.lock()
        if let w = waiter {
            waiter = nil
            timer?.cancel()
            timer = nil
            lock.unlock()
            w.resume(returning: event)
            return true
        }
        let counted: Bool
        if case .down = event { counted = false } else { counted = true }
        if counted, let limit, queued >= limit {
            lock.unlock()
            return false
        }
        if counted { queued += 1 }
        items.append(event)
        lock.unlock()
        return true
    }

    private func pop() -> PairEvent? {
        guard head < items.count else { return nil }
        let e = items[head]
        head += 1
        if head > 64, head * 2 > items.count {
            items.removeFirst(head)
            head = 0
        }
        if case .down = e {} else { queued -= 1 }
        return e
    }

    /// Nächstes Ereignis; nil = Zeitlimit [timeout] (Sekunden) abgelaufen bzw. Task abgebrochen.
    func next(timeout: TimeInterval?) async -> PairEvent? {
        await withTaskCancellationHandler {
            await withCheckedContinuation { (c: CheckedContinuation<PairEvent?, Never>) in
                lock.lock()
                if let e = pop() {
                    lock.unlock()
                    c.resume(returning: e)
                    return
                }
                if Task.isCancelled || (timeout ?? 1) <= 0 {
                    lock.unlock()
                    c.resume(returning: nil)
                    return
                }
                waiterId += 1
                let id = waiterId
                waiter = c
                if let timeout {
                    timer = Task { [weak self] in
                        try? await Task.sleep(nanoseconds: UInt64(timeout * 1_000_000_000))
                        if !Task.isCancelled { self?.expire(id) }
                    }
                }
                lock.unlock()
            }
        } onCancel: {
            expire(nil)
        }
    }

    private func expire(_ id: Int?) {
        lock.lock()
        guard let w = waiter, id == nil || id == waiterId else {
            lock.unlock()
            return
        }
        waiter = nil
        timer?.cancel()
        timer = nil
        lock.unlock()
        w.resume(returning: nil)
    }
}

/// Gemeinsames beider Seiten (PairingSession der App): Ereignisse sammeln, auf eine Nachricht warten, Datei senden bzw.
/// empfangen, abbrechen. Unterklassen legen fest, was sie annehmen ([expects]) und was jedes Warten sieht ([intercept]).
class PairingSession: @unchecked Sendable {
    let timeouts: PairTimeouts
    private let queue = PairEventQueue()
    private let flags = NSLock()
    private var cancelled = false
    private var cancelReason = PairProtocol.Reason.cancelled

    static let cancelPeer = ""
    /// Übertragen wird im Fenster von [PairProtocol.window] Stücken – das hier ist reichlich darüber (höchstens rund 8 MB).
    static let maxQueued = 256
    static let directPoll: TimeInterval = 0.5

    init(timeouts: PairTimeouts) {
        self.timeouts = timeouts
    }

    /// Von außen beendet ([cancel]).
    var isCancelled: Bool {
        flags.lock()
        defer { flags.unlock() }
        return cancelled
    }

    /// Von der Verbindung: blockiert nie. Nur, was zu diesem Ablauf gehört ([expects]), und nie mehr als [maxQueued] auf einmal –
    /// was darüber hinausgeht, fällt weg (beim Übertragen fordert die Gegenseite es als Lücke neu an).
    func deliver(_ event: PairEvent) {
        if case .down = event {
            queue.push(event)
            return
        }
        guard expects(event) else { return }
        queue.push(event, limit: PairingSession.maxQueued)
    }

    /// Gehört [event] zu diesem Ablauf? Sonst wird es gar nicht erst eingereiht.
    func expects(_ event: PairEvent) -> Bool { true }

    /// Sieht jedes Ereignis, auf das ein Schritt wartet.
    func intercept(_ event: PairEvent) async throws {}

    func nextEvent(timeout: TimeInterval?) async -> PairEvent? {
        await queue.next(timeout: timeout)
    }

    /// Von der Oberfläche: beenden, die Gegenseite bekommt CANCEL. [keep] = nur unterbrechen ([PairProtocol.Reason.paused]), sonst
    /// abbrechen ([PairProtocol.Reason.cancelled]).
    func cancel(keep: Bool = false) {
        flags.lock()
        cancelReason = keep ? PairProtocol.Reason.paused : PairProtocol.Reason.cancelled
        cancelled = true
        flags.unlock()
        queue.push(.down(peer: PairingSession.cancelPeer))
    }

    static func now() -> TimeInterval { ProcessInfo.processInfo.systemUptime }

    /// Nächste Nachricht vom Typ [type] von [peer] – andere Typen werden übergangen. CANCEL der Gegenseite, ein
    /// Verbindungsabbruch und das Zeitlimit enden mit [PairFailure].
    func await(_ peer: String, _ type: Int, _ timeout: TimeInterval) async throws -> PairMessage {
        try await awaitAny(peer, [type], timeout)
    }

    func awaitAny(_ peer: String, _ types: Set<Int>, _ timeout: TimeInterval) async throws -> PairMessage {
        let deadline = PairingSession.now() + timeout
        while true {
            let left = deadline - PairingSession.now()
            if left <= 0 { throw PairFailure(PairProtocol.Reason.timeout) }
            guard let event = await nextEvent(timeout: left) else { throw PairFailure(PairProtocol.Reason.timeout) }
            try checkDown(event, peer)
            try await intercept(event)
            guard case .message(let from, let m) = event, from == peer else { continue }
            if m.t == PairProtocol.Kind.cancel { throw PairFailure(m.reason, fromPeer: true) }
            if types.contains(m.t) { return m }
        }
    }

    /// Beendet von außen oder Verbindung zu [peer] weg.
    func checkDown(_ event: PairEvent, _ peer: String) throws {
        guard case .down(let from) = event else { return }
        flags.lock()
        let stopped = cancelled
        let reason = cancelReason
        flags.unlock()
        if from == PairingSession.cancelPeer || stopped { throw PairFailure(reason) }
        if from == peer { throw PairFailure(PairProtocol.Reason.disconnected) }
    }

    func send(_ link: PairLink, _ message: PairMessage) async throws {
        if !(await link.send(message)) { throw PairFailure(PairProtocol.Reason.disconnected) }
    }

    /// [file] ab [start] an [peer] senden, im Fenster von [PairProtocol.window] Stücken; bei einer Lücke, einem falschen Block
    /// oder ohne Bestätigung ab der letzten bestätigten Stelle neu. [directOnly]: Bleibt nur der Mesh-Node, pausiert es höchstens
    /// [PairTimeouts.direct] lang und endet dann mit [PairProtocol.Reason.relayOnly]. [progress] = bestätigt, gesamt, wartet.
    func sendFile(_ link: PairLink, _ peer: String, _ file: PairArchive, start: Int64, directOnly: Bool,
                  progress: (Int64, Int64, Bool) -> Void) async throws {
        let total = file.size
        let window = Int64(PairProtocol.window * PairProtocol.dataChunk)
        var sent = start
        var acked = start
        var lastProgress = PairingSession.now()
        progress(acked, total, false)
        while acked < total {
            if directOnly, !(await link.isDirect()) {
                try await awaitDirect(link, peer) { progress(acked, total, $0) }
                sent = acked
                lastProgress = PairingSession.now()
            }
            while sent < total, sent - acked < window {
                let chunk: Data
                do { chunk = try file.read(offset: sent, count: PairProtocol.dataChunk) } catch { throw PairFailure(PairProtocol.Reason.failed) }
                if chunk.isEmpty { throw PairFailure(PairProtocol.Reason.failed) }
                if !(await link.sendData(offset: sent, bytes: chunk)) { throw PairFailure(PairProtocol.Reason.disconnected) }
                sent += Int64(chunk.count)
            }
            guard let event = await nextEvent(timeout: timeouts.resend) else {
                if PairingSession.now() - lastProgress > timeouts.stall { throw PairFailure(PairProtocol.Reason.timeout) }
                sent = acked
                continue
            }
            try checkDown(event, peer)
            guard case .message(let from, let m) = event, from == peer else { continue }
            switch m.t {
            case PairProtocol.Kind.cancel:
                throw PairFailure(m.reason, fromPeer: true)
            case PairProtocol.Kind.ack:
                var moved = false
                if m.reason == PairProtocol.Reason.gap, m.size >= 0, m.size <= sent {
                    // Lücke oder falscher Block: Die Gegenseite hat genau m.size Byte – ab dort neu.
                    sent = m.size
                    acked = m.size
                    moved = true
                } else if m.reason != PairProtocol.Reason.gap, m.size > acked, m.size <= total {
                    acked = m.size
                    moved = true
                }
                if moved {
                    lastProgress = PairingSession.now()
                    progress(acked, total, false)
                }
            default:
                break
            }
        }
    }

    /// Nur noch über den Mesh-Node verbunden: warten, bis WLAN oder Bluetooth wieder da ist, höchstens [PairTimeouts.direct].
    private func awaitDirect(_ link: PairLink, _ peer: String, waiting: (Bool) -> Void) async throws {
        waiting(true)
        let deadline = PairingSession.now() + timeouts.direct
        while !(await link.isDirect()) {
            let left = deadline - PairingSession.now()
            if left <= 0 { throw PairFailure(PairProtocol.Reason.relayOnly) }
            guard let event = await nextEvent(timeout: min(left, PairingSession.directPoll)) else { continue }
            try checkDown(event, peer)
            if case .message(let from, let m) = event, from == peer, m.t == PairProtocol.Kind.cancel {
                throw PairFailure(m.reason, fromPeer: true)
            }
        }
        waiting(false)
    }

    /// Die Datei aus [offer] ab [start] von [peer] annehmen und Block für Block prüfen; bei einer Lücke einmal Bescheid geben, ab
    /// wo neu gesendet werden soll, bei einem falschen Block ab dessen Anfang. [progress] = empfangen, gesamt.
    func receiveFile(_ peer: String, _ link: PairLink, _ sink: PairSink, _ offer: PairOffer, start: Int64,
                     progress: (Int64, Int64) -> Void) async throws {
        let size = offer.size
        let blocks = offer.blocks
        var digest = SHA256()
        var at = start
        var chunks = 0
        var gapReported: Int64 = -1
        progress(at, size)
        while at < size {
            guard let event = await nextEvent(timeout: timeouts.stall) else { throw PairFailure(PairProtocol.Reason.timeout) }
            try checkDown(event, peer)
            try await intercept(event)
            guard event.peer == peer else { continue }
            switch event {
            case .message(_, let m):
                if m.t == PairProtocol.Kind.cancel { throw PairFailure(m.reason, fromPeer: true) }
            case .data(_, let offset, let bytes):
                if offset == at {
                    let n = Int(min(Int64(bytes.count), size - at))
                    if n <= 0 { continue }
                    var pos = 0
                    var bad: Int64 = -1
                    do {
                        while pos < n {
                            let end = blocks.map { $0.end($0.indexOf(at)) } ?? size
                            let take = Int(min(Int64(n - pos), end - at))
                            let part = bytes.subdata(in: bytes.startIndex + pos..<bytes.startIndex + pos + take)
                            try sink.write(part)
                            digest.update(data: part)
                            at += Int64(take)
                            pos += take
                            if let blocks, at == end {
                                let hash = Data(digest.finalize())
                                digest = SHA256()
                                let index = blocks.indexOf(end - 1)
                                if !blocks.matches(index, hash) {
                                    bad = blocks.start(index)
                                    break
                                }
                                try sink.commit(at)
                            }
                        }
                        if bad >= 0 {
                            // Falscher Block: verwerfen und ab seinem Anfang neu holen.
                            try sink.rewind(bad)
                        }
                    } catch let f as PairFailure {
                        throw f
                    } catch {
                        throw PairFailure(PairProtocol.Reason.failed)
                    }
                    if bad >= 0 {
                        digest = SHA256()
                        at = bad
                        gapReported = bad
                        progress(at, size)
                        try await send(link, PairMessage(PairProtocol.Kind.ack, size: bad, reason: PairProtocol.Reason.gap))
                        continue
                    }
                    chunks += 1
                    progress(at, size)
                    if chunks % PairProtocol.ackEvery == 0 || at == size {
                        try await send(link, PairMessage(PairProtocol.Kind.ack, size: at))
                    }
                } else if offset > at, gapReported != at {
                    gapReported = at
                    try await send(link, PairMessage(PairProtocol.Kind.ack, size: at, reason: PairProtocol.Reason.gap))
                }
                // Schon da (nach einem Neuanfang): übergehen.
            case .down:
                break
            }
        }
    }
}
