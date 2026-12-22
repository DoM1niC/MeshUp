import Foundation
import Network

/// Ein beliebiger bidirektionaler Bytestrom (mesh/link/DuplexStream in der App): TCP zum Mesh-Node, Tunnel darüber, später
/// WLAN. Gelesen wird von genau einer Aufgabe; Schreiben reiht die Bytes in Aufrufreihenfolge ein und kehrt sofort zurück.
public protocol ByteStream: AnyObject, Sendable {
    var description: String { get }
    func read(exactly count: Int) async throws -> Data
    func send(_ data: Data)
    /// Wie [send]; [onSent], sobald die Bytes beim System angekommen sind (Fortschritt großer Frames, SecureLink.onChunkSent).
    func send(_ data: Data, onSent: @escaping @Sendable () -> Void)
    func close()
}

extension ByteStream {
    /// Ohne Rückmeldung vom System: gilt mit dem Einreihen als übergeben.
    public func send(_ data: Data, onSent: @escaping @Sendable () -> Void) {
        send(data)
        onSent()
    }
}

public struct StreamClosed: Error, CustomStringConvertible {
    public let description: String
    public init(_ description: String = "Verbindung geschlossen") { self.description = description }
}

/// TCP über Network.framework. Läuft auf iOS und macOS (Tests) gleich.
public final class TCPStream: ByteStream, @unchecked Sendable {
    private let connection: NWConnection
    private let queue: DispatchQueue
    private let lock = NSLock()
    private var buffer = Data()
    private var closed = false
    public let description: String

    init(connection: NWConnection, description: String) {
        self.connection = connection
        self.description = description
        queue = DispatchQueue(label: "meshup.tcp.\(description)")
    }

    /// Verbindet zu host:port; scheitert nach [timeout] Sekunden (der Node bzw. das Gerät antwortet nicht).
    public static func connect(host: String, port: Int, timeout: TimeInterval = 8) async throws -> TCPStream {
        guard let p = NWEndpoint.Port(rawValue: UInt16(clamping: port)) else { throw StreamClosed("Ungültiger Port") }
        let options = NWProtocolTCP.Options()
        options.noDelay = true
        options.connectionTimeout = Int(timeout.rounded(.up))
        let params = NWParameters(tls: nil, tcp: options)
        let connection = NWConnection(host: NWEndpoint.Host(host), port: p, using: params)
        let stream = TCPStream(connection: connection, description: "\(host):\(port)")
        try await stream.start(timeout: timeout)
        return stream
    }

    /// Eingehende Verbindung (Listener im WLAN) annehmen.
    static func accept(_ connection: NWConnection, description: String? = nil, timeout: TimeInterval = 8) async throws -> TCPStream {
        let stream = TCPStream(connection: connection, description: description ?? "\(connection.endpoint)")
        try await stream.start(timeout: timeout)
        return stream
    }

    private func start(timeout: TimeInterval) async throws {
        let once = OnceFlag()
        try await withCheckedThrowingContinuation { (cont: CheckedContinuation<Void, Error>) in
            connection.stateUpdateHandler = { [weak self] state in
                switch state {
                case .ready:
                    if once.set() { cont.resume() }
                case .failed(let error):
                    if once.set() { cont.resume(throwing: error) }
                    self?.markClosed()
                case .waiting(let error):
                    // Kein Weg ins Netz bzw. Gegenseite lehnt ab: nicht endlos warten.
                    if once.set() { cont.resume(throwing: error) }
                    self?.connection.cancel()
                case .cancelled:
                    if once.set() { cont.resume(throwing: StreamClosed()) }
                    self?.markClosed()
                default:
                    break
                }
            }
            connection.start(queue: queue)
            queue.asyncAfter(deadline: .now() + timeout) { [weak self] in
                if once.set() {
                    cont.resume(throwing: StreamClosed("Zeitüberschreitung beim Verbinden"))
                    self?.connection.cancel()
                }
            }
        }
    }

    private func markClosed() {
        lock.withLock { closed = true }
    }

    public func read(exactly count: Int) async throws -> Data {
        while true {
            switch takeBuffered(count) {
            case .data(let out): return out
            case .closed: throw StreamClosed()
            case .needMore: append(try await receiveChunk())
            }
        }
    }

    private enum Buffered { case data(Data), closed, needMore }

    private func takeBuffered(_ count: Int) -> Buffered {
        lock.withLock {
            if buffer.count >= count {
                let out = Data(buffer.prefix(count))
                buffer.dropFront(count)
                return .data(out)
            }
            return closed ? .closed : .needMore
        }
    }

    private func append(_ chunk: Data) {
        lock.withLock { buffer.append(chunk) }
    }

    private func receiveChunk() async throws -> Data {
        try await withCheckedThrowingContinuation { (cont: CheckedContinuation<Data, Error>) in
            connection.receive(minimumIncompleteLength: 1, maximumLength: 256 * 1024) { [weak self] data, _, isComplete, error in
                if let data, !data.isEmpty {
                    cont.resume(returning: data)
                } else if let error {
                    self?.markClosed()
                    cont.resume(throwing: error)
                } else if isComplete {
                    self?.markClosed()
                    cont.resume(throwing: StreamClosed("Gegenseite hat geschlossen"))
                } else {
                    cont.resume(returning: Data())
                }
            }
        }
    }

    public func send(_ data: Data) {
        connection.send(content: data, completion: .contentProcessed { [weak self] error in
            if error != nil { self?.close() }
        })
    }

    public func send(_ data: Data, onSent: @escaping @Sendable () -> Void) {
        connection.send(content: data, completion: .contentProcessed { [weak self] error in
            if error != nil { self?.close() } else { onSent() }
        })
    }

    public func close() {
        markClosed()
        connection.cancel()
    }
}

/// Einmal-Schalter für Fortsetzungen, die mehrere Auslöser haben (Zustand, Zeitlimit).
final class OnceFlag: @unchecked Sendable {
    private let lock = NSLock()
    private var done = false

    /// true nur beim ersten Aufruf.
    func set() -> Bool {
        lock.lock()
        defer { lock.unlock() }
        if done { return false }
        done = true
        return true
    }
}

/// Führt [operation] aus; dauert es länger als [seconds], wird [onTimeout] aufgerufen (z. B. den Strom schließen) und der
/// Fehler der Operation weitergereicht.
func withDeadline<T: Sendable>(seconds: TimeInterval, onTimeout: @escaping @Sendable () -> Void, _ operation: () async throws -> T) async throws -> T {
    let timer = Task {
        try await Task.sleep(nanoseconds: UInt64(seconds * 1_000_000_000))
        onTimeout()
    }
    defer { timer.cancel() }
    return try await operation()
}

extension Data {
    /// Die ersten [count] Bytes weg – samt Speicher: removeFirst rückt nur den Anfang weiter, der Puffer einer langen Verbindung
    /// wüchse sonst immer weiter.
    mutating func dropFront(_ count: Int) {
        removeFirst(count)
        if isEmpty {
            self = Data()
        } else if startIndex > 1 << 20 {
            self = Data(self)
        }
    }
}
