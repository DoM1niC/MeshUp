import Foundation

/// Was eine abgebrochene Übertragung für den nächsten Versuch aufhebt (PairingStore der App), in einem eigenen Ordner: am
/// Empfänger der empfangene Teil (in.meshup) mit Konto, Absender und Schnappschuss ([Incoming], in.state). Ein Teilstand gehört
/// nur zu genau einem Schnappschuss (Kennung und Prüfsummen); wie viel davon taugt, zeigen die Prüfsummen je Block
/// ([PairBlocks.verifiedPrefix]). Älter als [PairProtocol.resumeMaxAgeMs] gilt er als veraltet.
///
/// Anders als in der App liegen die Angaben unversiegelt (ohne Geheimnis des Codes – der Umzug zeigt nach jedem Start einen neuen);
/// die Daten selbst sind an den Geräteschlüssel des Empfängers verschlüsselt.
public final class PairingStore: @unchecked Sendable {
    /// Empfangener Teil von Schnappschuss [snapshot] (hex) des Kontos [account] über das Gerät [primary].
    struct Incoming: Codable, Equatable {
        var account: String
        var primary: String
        var accountName: String
        var snapshot: String
        var createdAt: Int64
        var content: Int
        var size: Int64
        var block: Int
        /// SHA-256 über alle Prüfsummen ([PairBlocks.fingerprint]).
        var fingerprint: String
        var savedAt: Int64
        /// Geheimnis des Codes und Geräteschlüssel (öffentlich, hex), an den die Datei verschlüsselt ist: Nach einem Neustart zeigt
        /// das neue Gerät denselben Code und setzt fort (PairingStore.Incoming.secret der App; der private Schlüssel liegt im
        /// Schlüsselbund unter [PairingArchive.pendingDeviceName]). Fehlt bei Teilständen älterer Versionen.
        var secret: String?
        var device: String?
    }

    let dir: URL
    private let clock: @Sendable () -> Int64

    public init(dir: URL, clock: @escaping @Sendable () -> Int64 = { Store.now() }) {
        self.dir = dir
        self.clock = clock
    }

    public var inFile: URL { dir.appendingPathComponent("in.meshup") }
    private var inMeta: URL { dir.appendingPathComponent("in.state") }

    /// Teilstand, solange er nicht veraltet ist; sonst nil.
    func incoming() -> Incoming? {
        guard let data = try? Data(contentsOf: inMeta), let meta = try? JSONDecoder().decode(Incoming.self, from: data) else { return nil }
        let age = clock() - meta.savedAt
        return age >= 0 && age <= PairProtocol.resumeMaxAgeMs ? meta : nil
    }

    public func dropIncoming() {
        try? FileManager.default.removeItem(at: inMeta)
        try? FileManager.default.removeItem(at: inFile)
    }

    /// Für INFO: Teilstand von Konto [account] über [primary] – Schnappschuss und ungefähr, wie viel da ist (ganze Blöcke;
    /// geprüft wird erst beim Fortsetzen).
    public func partial(account: String, primary: String) -> PairPartial? {
        guard let meta = incoming(), meta.account == account, meta.primary == primary, let snapshot = Data(hex: meta.snapshot) else { return nil }
        return PairPartial(snapshot: snapshot, have: have(meta))
    }

    func have(_ meta: Incoming) -> Int64 {
        let length = min(max(0, AccountBackup.fileSize(inFile)), meta.size)
        return length == meta.size || meta.block <= 0 ? length : length / Int64(meta.block) * Int64(meta.block)
    }

    /// Senke für [offer]: Gehört der Teilstand zu genau diesem Schnappschuss, geht es hinter dem letzten geprüften Block weiter;
    /// sonst beginnt ein neuer Teilstand.
    public func openSink(account: String, primary: String, accountName: String, offer: PairOffer, code: PairCode? = nil) throws -> PairSink {
        let meta = incoming()
        var start: Int64 = 0
        if let meta, let blocks = offer.blocks, let snapshot = offer.snapshot, meta.account == account, meta.primary == primary,
           meta.snapshot == snapshot.hex, meta.size == offer.size, meta.fingerprint == blocks.fingerprint().hex {
            if let handle = try? FileHandle(forReadingFrom: inFile) {
                defer { try? handle.close() }
                start = blocks.verifiedPrefix(AccountBackup.fileSize(inFile)) { offset, count in
                    (try? handle.seek(toOffset: UInt64(offset))).flatMap { try? handle.read(upToCount: count) } ?? Data()
                }
            }
        } else {
            dropIncoming()
            try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
            // Ohne Schnappschuss und Prüfsummen gibt es nichts fortzusetzen.
            if let blocks = offer.blocks, let snapshot = offer.snapshot {
                let next = Incoming(account: account, primary: primary, accountName: accountName, snapshot: snapshot.hex,
                                    createdAt: offer.createdAt, content: offer.media, size: offer.size, block: blocks.blockSize,
                                    fingerprint: blocks.fingerprint().hex, savedAt: clock(), secret: code?.secret.hex, device: code?.deviceKey)
                try JSONEncoder().encode(next).write(to: inMeta, options: .atomic)
            }
        }
        return try FileSink(inFile, start: start)
    }

    /// Eine Datei, die einmal gesendet wird: frische Kennung, Prüfsummen (liest die Datei einmal), ohne Ablage.
    public func oneOff(_ file: URL) throws -> PairArchive {
        try FileArchive(file, snapshot: Crypto.randomBytes(PairProtocol.snapshotSize), createdAt: clock())
    }
}

/// Datei zum Senden, Stück für Stück gelesen.
final class FileArchive: PairArchive, @unchecked Sendable {
    let size: Int64
    let snapshot: Data
    let createdAt: Int64
    let blocks: PairBlocks
    private let handle: FileHandle
    private let lock = NSLock()

    init(_ file: URL, snapshot: Data, createdAt: Int64) throws {
        handle = try FileHandle(forReadingFrom: file)
        size = AccountBackup.fileSize(file)
        guard size > 0 else { throw PairFailure(PairProtocol.Reason.failed) }
        self.snapshot = snapshot
        self.createdAt = createdAt
        let h = handle
        blocks = try PairBlocks.of(size: size) { offset, count in
            try h.seek(toOffset: UInt64(offset))
            return try h.read(upToCount: count) ?? Data()
        }
    }

    func read(offset: Int64, count: Int) throws -> Data {
        lock.lock()
        defer { lock.unlock() }
        guard offset < size else { return Data() }
        try handle.seek(toOffset: UInt64(offset))
        return try handle.read(upToCount: Int(min(Int64(count), size - offset))) ?? Data()
    }

    func close() {
        lock.lock()
        defer { lock.unlock() }
        try? handle.close()
    }
}

/// Empfangener Teil: ab [start] weiterschreiben, gepuffert; [commit] gibt den Puffer ans System.
final class FileSink: PairSink {
    let start: Int64
    private let handle: FileHandle
    private var buffer = Data()
    private static let bufferSize = 256 * 1024

    init(_ file: URL, start: Int64) throws {
        try FileManager.default.createDirectory(at: file.deletingLastPathComponent(), withIntermediateDirectories: true)
        if !FileManager.default.fileExists(atPath: file.path) { FileManager.default.createFile(atPath: file.path, contents: nil) }
        handle = try FileHandle(forWritingTo: file)
        try handle.truncate(atOffset: UInt64(start))
        try handle.seek(toOffset: UInt64(start))
        self.start = start
    }

    func write(_ bytes: Data) throws {
        buffer.append(bytes)
        if buffer.count >= FileSink.bufferSize { try flush() }
    }

    func commit(_ offset: Int64) throws { try flush() }

    func rewind(_ offset: Int64) throws {
        try flush()
        try handle.truncate(atOffset: UInt64(offset))
        try handle.seek(toOffset: UInt64(offset))
    }

    func close() {
        try? flush()
        try? handle.close()
    }

    private func flush() throws {
        guard !buffer.isEmpty else { return }
        try handle.write(contentsOf: buffer)
        buffer.removeAll(keepingCapacity: true)
    }
}
