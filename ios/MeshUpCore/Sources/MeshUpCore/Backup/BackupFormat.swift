import Foundation

/// Kosten von Argon2id (KdfParams der App); sie stehen im Kopf und lassen sich so später erhöhen.
public struct KdfParams: Sendable, Equatable {
    public var memoryKiB: Int
    public var iterations: Int
    public var parallelism: Int

    public init(memoryKiB: Int, iterations: Int, parallelism: Int) {
        self.memoryKiB = memoryKiB
        self.iterations = iterations
        self.parallelism = parallelism
    }

    public static let `default` = KdfParams(memoryKiB: 64 * 1024, iterations: 3, parallelism: 1)

    public var isSane: Bool {
        (8 * 1024...256 * 1024).contains(memoryKiB) && (1...20).contains(iterations) && (1...8).contains(parallelism)
    }

    var argon2: Argon2id.Parameters { .init(memoryKiB: memoryKiB, iterations: iterations, parallelism: parallelism) }
}

/// Öffentlicher Backup-Schlüssel samt Salz und Kosten (BackupRecipient der App) – zum Verschlüsseln genügt er.
public struct BackupRecipient: Sendable, Equatable {
    public var publicKey: Data
    public var salt: Data
    public var kdf: KdfParams

    public init(publicKey: Data, salt: Data, kdf: KdfParams) {
        self.publicKey = publicKey
        self.salt = salt
        self.kdf = kdf
    }

    public static let encodedSize = 58

    /// Version 1 | Schlüssel 32 | Salz 16 | Speicher u32 | Durchläufe u32 | Parallelität u8 (Big Endian).
    public func encode() -> Data {
        var d = Data([1])
        d.append(publicKey)
        d.append(salt)
        d.append(contentsOf: BackupFormat.be32(kdf.memoryKiB))
        d.append(contentsOf: BackupFormat.be32(kdf.iterations))
        d.append(UInt8(kdf.parallelism))
        return d
    }

    public static func decode(_ bytes: Data) -> BackupRecipient? {
        let b = [UInt8](bytes)
        guard b.count == encodedSize, b[0] == 1 else { return nil }
        let kdf = KdfParams(memoryKiB: BackupFormat.readBE32(b, 49), iterations: BackupFormat.readBE32(b, 53), parallelism: Int(b[57]))
        guard kdf.isSane else { return nil }
        return BackupRecipient(publicKey: Data(b[1..<33]), salt: Data(b[33..<49]), kdf: kdf)
    }
}

/// Fehler wie BackupException.Reason der App.
public struct BackupError: Error, Equatable, CustomStringConvertible {
    public enum Reason: String, Sendable {
        case notABackup = "NOT_A_BACKUP"
        case newerVersion = "NEWER_VERSION"
        case invalid = "INVALID"
        case wrongPassword = "WRONG_PASSWORD"
        case corrupt = "CORRUPT"
        case truncated = "TRUNCATED"
        case incomplete = "INCOMPLETE"
        case keyMismatch = "KEY_MISMATCH"
        case newerDatabase = "NEWER_DATABASE"
        case noSpace = "NO_SPACE"
    }

    public var reason: Reason
    public var detail: String?

    /// [detail] beim Wiederherstellen aus dem Backup eines Zweitgeräts (ohne Kontoschlüssel, pair_backup_secondary der App).
    public static let secondaryBackup = "Backup eines Zweitgeräts"

    public init(_ reason: Reason, _ detail: String? = nil) {
        self.reason = reason
        self.detail = detail
    }

    public var description: String { detail ?? reason.rawValue }
}

/// Verschlüsselter Container für Backups und die Kontoübertragung (backup/BackupFormat.kt, Dateiendung `.meshup`), Version 2:
/// Kopf 103 Byte („MESHUPKB“, Version, KDF, Kosten, Salz, ephemerer X25519-Schlüssel, Stückgröße, HMAC), dann Stücke
/// `u32 Länge | u8 Flag | ChaCha20-Poly1305` mit Zähler-Nonce. Version 1 bleibt lesbar.
public enum BackupFormat {
    static let magic = Data("MESHUPKB".utf8)
    public static let version = 2
    static let kdfArgon2id = 1
    public static let headerSize = 103
    public static let chunkSize = 64 * 1024
    static let macOffset = 71
    static let tag = 16
    static let minChunk = 1024
    static let maxChunk = 4 * 1024 * 1024
    static let v1Chunk = 64 * 1024
    static let keyLabel = "MeshUp-Backup/2 X25519"
    static let headerLabel = Data("MeshUp-Backup/2 header".utf8)
    static let dataLabel = Data("MeshUp-Backup/2 data".utf8)

    /// Backup-Schlüssel aus dem Passwort (langsam: Argon2id über das NFC-normalisierte Passwort als UTF-8).
    public static func deriveKeyPair(password: String, salt: Data, kdf: KdfParams) throws -> KeyPair {
        let seed = Argon2id.hash(password: Data(password.precomposedStringWithCanonicalMapping.utf8), salt: salt, parameters: kdf.argon2)
        return try KeyPair.fromPrivate(Crypto.derive(secret: seed, label: keyLabel))
    }

    /// Neuer Backup-Schlüssel zu einem Passwort, mit frischem Salz.
    public static func recipient(for password: String, kdf: KdfParams = .default, salt: Data = Crypto.randomBytes(16)) throws -> BackupRecipient {
        BackupRecipient(publicKey: try deriveKeyPair(password: password, salt: salt, kdf: kdf).publicKey, salt: salt, kdf: kdf)
    }

    /// Passt das Passwort zum gespeicherten Backup-Schlüssel? (Langsam.)
    public static func matches(password: String, _ recipient: BackupRecipient) -> Bool {
        guard let keys = try? deriveKeyPair(password: password, salt: recipient.salt, kdf: recipient.kdf) else { return false }
        return Crypto.constantTimeEquals(keys.publicKey, recipient.publicKey)
    }

    /// HKDF-SHA256 mit zwei Ausgaben: Kopf- und Datenschlüssel nur für diese Datei.
    static func fileKeys(shared: Data, ephemeral: Data, recipient: Data) -> (header: Data, data: Data) {
        let prk = Crypto.hmacSha256(key: ephemeral + recipient, shared)
        return (Crypto.hmacSha256(key: prk, headerLabel, Data([1])), Crypto.hmacSha256(key: prk, dataLabel, Data([1])))
    }

    static func nonce(_ counter: UInt64) -> Data {
        var n = Data(count: 4)
        withUnsafeBytes(of: counter.littleEndian) { n.append(contentsOf: $0) }
        return n
    }

    static func be32(_ v: Int) -> [UInt8] {
        let u = UInt32(truncatingIfNeeded: v)
        return [UInt8(u >> 24), UInt8(u >> 16 & 0xFF), UInt8(u >> 8 & 0xFF), UInt8(u & 0xFF)]
    }

    static func readBE32(_ b: [UInt8], _ at: Int) -> Int {
        Int(UInt32(b[at]) << 24 | UInt32(b[at + 1]) << 16 | UInt32(b[at + 2]) << 8 | UInt32(b[at + 3]))
    }

    /// Kopf lesen (schnell); entschlüsselt wird erst mit [SealedBackup.decrypt]. [source] liefert bis zu n Bytes, leer = Ende.
    public static func open(_ source: @escaping (Int) throws -> Data) throws -> SealedBackup {
        let input = ByteSource(source)
        let first = try input.read(9)
        guard first.count >= 8, first.prefix(8) == magic else { throw BackupError(.notABackup) }
        guard first.count == 9 else { throw BackupError(.truncated) }
        switch first[8] {
        case 1:
            let rest = [UInt8](try input.readFully(25, or: .truncated))
            let kdf = KdfParams(memoryKiB: readBE32(rest, 0), iterations: readBE32(rest, 4), parallelism: Int(rest[8]))
            guard kdf.isSane else { throw BackupError(.invalid) }
            return SealedBackup(input: input, version: 1, kdf: kdf, salt: Data(rest[9..<25]), chunkSize: v1Chunk, header: nil, ephemeral: nil)
        case 2:
            let rest = [UInt8](try input.readFully(headerSize - 9, or: .truncated))
            let header = first + Data(rest)
            let h = [UInt8](header)
            guard Int(h[9]) == kdfArgon2id else { throw BackupError(.newerVersion) }
            let kdf = KdfParams(memoryKiB: readBE32(h, 10), iterations: readBE32(h, 14), parallelism: Int(h[18]))
            let chunk = readBE32(h, 67)
            guard kdf.isSane, (minChunk...maxChunk).contains(chunk) else { throw BackupError(.invalid) }
            return SealedBackup(input: input, version: 2, kdf: kdf, salt: Data(h[19..<35]), chunkSize: chunk, header: header, ephemeral: Data(h[35..<67]))
        case 0:
            throw BackupError(.invalid)
        default:
            throw BackupError(.newerVersion)
        }
    }

    /// Datei aus dem Speicher öffnen.
    public static func open(data: Data) throws -> SealedBackup {
        var rest = data[...]
        return try open { n in
            let part = rest.prefix(n)
            rest = rest.dropFirst(part.count)
            return Data(part)
        }
    }
}

/// Liest genau so viele Bytes wie verlangt (oder bis zum Ende).
final class ByteSource {
    private let source: (Int) throws -> Data
    private var pending = Data()

    init(_ source: @escaping (Int) throws -> Data) {
        self.source = source
    }

    func read(_ n: Int) throws -> Data {
        while pending.count < n {
            let more = try source(max(n - pending.count, 64 * 1024))
            if more.isEmpty { break }
            pending.append(more)
        }
        let out = pending.prefix(n)
        pending = Data(pending.dropFirst(out.count))
        return Data(out)
    }

    func readFully(_ n: Int, or reason: BackupError.Reason) throws -> Data {
        let d = try read(n)
        guard d.count == n else { throw BackupError(reason) }
        return d
    }

    var atEnd: Bool {
        get throws { try read(1).isEmpty }
    }
}

/// Geöffnete Datei, Kopf gelesen.
public final class SealedBackup {
    let input: ByteSource
    public let version: Int
    public let kdf: KdfParams
    public let salt: Data
    let chunkSize: Int
    let header: Data?
    let ephemeral: Data?

    init(input: ByteSource, version: Int, kdf: KdfParams, salt: Data, chunkSize: Int, header: Data?, ephemeral: Data?) {
        self.input = input
        self.version = version
        self.kdf = kdf
        self.salt = salt
        self.chunkSize = chunkSize
        self.header = header
        self.ephemeral = ephemeral
    }

    /// Schlüssel ableiten (langsam) und prüfen: falsches Passwort fällt bei Version 2 am Kopf-MAC auf.
    public func decrypt(password: String) throws -> BackupPlaintext {
        if version == 1 {
            let key = Argon2id.hash(password: Data(password.utf8), salt: salt, parameters: kdf.argon2)
            return try BackupPlaintext(input: input, key: key, chunkSize: chunkSize, strict: false)
        }
        return try decrypt(keys: try BackupFormat.deriveKeyPair(password: password, salt: salt, kdf: kdf))
    }

    /// Mit dem privaten Schlüssel des Empfängers (Kopplungsdatei an einen Geräteschlüssel).
    public func decrypt(privateKey: Data) throws -> BackupPlaintext {
        guard version == 2 else { throw BackupError(.invalid) }
        return try decrypt(keys: try KeyPair.fromPrivate(privateKey))
    }

    private func decrypt(keys: KeyPair) throws -> BackupPlaintext {
        guard let ephemeral, let header else { throw BackupError(.invalid) }
        let shared: Data
        do { shared = try Crypto.dh(keys.privateKey, ephemeral) } catch { throw BackupError(.invalid) }
        let k = BackupFormat.fileKeys(shared: shared, ephemeral: ephemeral, recipient: keys.publicKey)
        let expected = Crypto.hmacSha256(key: k.header, header.prefix(BackupFormat.macOffset))
        guard Crypto.constantTimeEquals(expected, header.subdata(in: BackupFormat.macOffset..<BackupFormat.headerSize)) else {
            throw BackupError(.wrongPassword)
        }
        return try BackupPlaintext(input: input, key: k.data, chunkSize: chunkSize, strict: true)
    }
}

/// Klartext Stück für Stück, jedes geprüft; nach dem letzten Stück muss die Datei enden.
public final class BackupPlaintext {
    private let input: ByteSource
    private let key: Data
    private let chunkSize: Int
    private let strict: Bool
    private var counter: UInt64 = 0
    private var chunk = Data()
    private var finished = false

    init(input: ByteSource, key: Data, chunkSize: Int, strict: Bool) throws {
        self.input = input
        self.key = key
        self.chunkSize = chunkSize
        self.strict = strict
        // Version 1 hat keinen Kopf-MAC: erst das erste Stück zeigt, ob das Passwort stimmt.
        if !strict { _ = try next() }
    }

    private func next() throws -> Bool {
        if finished { return false }
        let lenBytes = [UInt8](try input.readFully(4, or: .truncated))
        let len = BackupFormat.readBE32(lenBytes, 0)
        let maxLen = chunkSize + BackupFormat.tag + (strict ? 0 : 64)
        guard (BackupFormat.tag...maxLen).contains(len) else { throw BackupError(.corrupt) }
        let flag = try input.readFully(1, or: .truncated)[0]
        guard flag <= 1 else { throw BackupError(.corrupt) }
        if strict && flag == 0 && len != chunkSize + BackupFormat.tag { throw BackupError(.corrupt) }
        let sealed = try input.readFully(len, or: .truncated)
        do {
            chunk = try Crypto.aeadDecrypt(key: key, nonce: BackupFormat.nonce(counter), ad: Data([flag]), ciphertext: sealed)
        } catch {
            throw BackupError(!strict && counter == 0 ? .wrongPassword : .corrupt)
        }
        counter += 1
        if flag == 1 {
            finished = true
            guard try input.atEnd else { throw BackupError(.corrupt) }
        }
        return true
    }

    /// Bis zu [maxCount] Bytes; leer = Ende (das letzte Stück ist gelesen und geprüft).
    public func read(_ maxCount: Int = 64 * 1024) throws -> Data {
        while chunk.isEmpty {
            if !(try next()) { return Data() }
        }
        let out = chunk.prefix(maxCount)
        chunk = Data(chunk.dropFirst(out.count))
        return Data(out)
    }

    /// Den Rest lesen – erst das letzte Stück beweist, dass nichts fehlt.
    public func drain() throws {
        while !(try read()).isEmpty {}
    }
}

/// Puffert in Stücke, verschlüsselt jedes; erst [finish] schreibt das letzte Stück.
public final class BackupWriter {
    private let sink: (Data) throws -> Void
    private let key: Data
    private let chunkSize: Int
    private var buffer = Data()
    private var counter: UInt64 = 0
    private var finished = false
    public private(set) var bytesWritten: Int64 = 0

    public init(recipient: BackupRecipient, chunkSize: Int = BackupFormat.chunkSize, ephemeral: KeyPair = .generate(),
                sink: @escaping (Data) throws -> Void) throws {
        precondition((BackupFormat.minChunk...BackupFormat.maxChunk).contains(chunkSize))
        precondition(recipient.kdf.isSane)
        self.sink = sink
        self.chunkSize = chunkSize
        let keys = BackupFormat.fileKeys(shared: try Crypto.dh(ephemeral.privateKey, recipient.publicKey), ephemeral: ephemeral.publicKey,
                                         recipient: recipient.publicKey)
        key = keys.data
        var header = BackupFormat.magic
        header.append(UInt8(BackupFormat.version))
        header.append(UInt8(BackupFormat.kdfArgon2id))
        header.append(contentsOf: BackupFormat.be32(recipient.kdf.memoryKiB))
        header.append(contentsOf: BackupFormat.be32(recipient.kdf.iterations))
        header.append(UInt8(recipient.kdf.parallelism))
        header.append(recipient.salt)
        header.append(ephemeral.publicKey)
        header.append(contentsOf: BackupFormat.be32(chunkSize))
        header.append(Crypto.hmacSha256(key: keys.header, header))
        try emit(header)
    }

    private func emit(_ d: Data) throws {
        try sink(d)
        bytesWritten += Int64(d.count)
    }

    public func write(_ data: Data) throws {
        precondition(!finished, "Backup schon abgeschlossen")
        var rest = data[...]
        while !rest.isEmpty {
            if buffer.count == chunkSize { try seal(last: false) }
            let n = min(rest.count, chunkSize - buffer.count)
            buffer.append(rest.prefix(n))
            rest = rest.dropFirst(n)
        }
    }

    /// Schreibt das letzte Stück. Ohne diesen Aufruf bleibt die Datei erkennbar unvollständig.
    public func finish() throws {
        guard !finished else { return }
        try seal(last: true)
        finished = true
    }

    private func seal(last: Bool) throws {
        let flag: UInt8 = last ? 1 : 0
        let sealed = try Crypto.aeadEncrypt(key: key, nonce: BackupFormat.nonce(counter), ad: Data([flag]), plaintext: buffer)
        counter += 1
        var out = Data(BackupFormat.be32(sealed.count))
        out.append(flag)
        out.append(sealed)
        try emit(out)
        buffer.removeAll(keepingCapacity: true)
    }
}
