import Foundation

/// Eine per Noise_XX verschlüsselte und beidseitig authentifizierte Verbindung (mesh/link/SecureLink.kt).
///
/// Auf dem Draht: „MSHU“ 0x01 (vom Initiator), dann je Noise-Nachricht `u16 Länge | Bytes`. Nachricht 2 trägt das Hello des
/// Antwortenden, Nachricht 3 das des Initiators. Danach wird ein Frame `Typ | Inhalt` in Stücke zu höchstens [chunk] Byte
/// geteilt; jedes Stück beginnt mit einem Flag-Byte (Bit 0 = letztes) und geht verschlüsselt als eigene Noise-Nachricht.
public final class SecureLink: @unchecked Sendable {
    static let magic = Data([0x4d, 0x53, 0x48, 0x55, 0x01]) // „MSHU“ 1
    static let prologue = Data("MeshUp-link/1".utf8)
    static let chunk = 60_000
    static let maxFrame = Envelope.maxSize + 64 * 1024
    /// Stücke je Frame (MAX_PARTS in mesh/securelink.js und relay.js): Alle Absender teilen zu 60000 Byte (höchstens 14) –
    /// leere Stücke ohne Ende hielten sonst den Speicher.
    static let maxParts = 1024
    static let handshakeTimeout: TimeInterval = 20

    private let stream: ByteStream
    private let sendCipher: CipherState
    private let recvCipher: CipherState
    private let writeLock = NSLock()
    private let progressLock = NSLock()
    private var chunkReceivedAt: Date?
    private var chunkSentAt: Date?
    public let remoteKey: Data
    public let remoteHello: Hello
    public let initiator: Bool
    public let handshakeHash: Data

    public var description: String { stream.description }

    private init(stream: ByteStream, send: CipherState, recv: CipherState, remoteKey: Data, remoteHello: Hello, initiator: Bool, handshakeHash: Data) {
        self.stream = stream
        sendCipher = send
        recvCipher = recv
        self.remoteKey = remoteKey
        self.remoteHello = remoteHello
        self.initiator = initiator
        self.handshakeHash = handshakeHash
    }

    /// Führt den Noise_XX-Handshake aus. [refuse]: Als Initiator kennen wir die Gegenseite nach Nachricht 2 – ist sie
    /// abzuweisen (blockiert), bricht der Handshake ab, bevor unser Hello sie erreicht. [ephemeral] nur für Tests.
    public static func handshake(
        stream: ByteStream,
        identity: KeyPair,
        hello: Hello,
        initiator: Bool,
        ephemeral: KeyPair? = nil,
        refuse: @Sendable (Data) -> Bool = { _ in false }
    ) async throws -> SecureLink {
        try await withDeadline(seconds: handshakeTimeout, onTimeout: { stream.close() }) {
            let hs = try HandshakeState(pattern: .xx, initiator: initiator, prologue: prologue, localStatic: identity, ephemeral: ephemeral)
            let myHello = hello.encode()
            let remoteHelloBytes: Data
            if initiator {
                stream.send(magic + frame(try hs.writeMessage()))
                remoteHelloBytes = try hs.readMessage(try await readNoiseMessage(stream))
                if let remote = hs.remoteStaticKey, refuse(remote) {
                    stream.close()
                    throw ProtocolError("Gegenseite abgewiesen")
                }
                stream.send(frame(try hs.writeMessage(myHello)))
            } else {
                let m = try await stream.read(exactly: magic.count)
                guard m == magic else { throw ProtocolError("Kein MeshUp-Gegenüber") }
                _ = try hs.readMessage(try await readNoiseMessage(stream))
                stream.send(frame(try hs.writeMessage(myHello)))
                remoteHelloBytes = try hs.readMessage(try await readNoiseMessage(stream))
            }
            let remoteHello: Hello
            do {
                remoteHello = try Hello.decode(remoteHelloBytes)
            } catch {
                throw ProtocolError("Ungültiges Hello: \(error)")
            }
            guard let remoteKey = hs.remoteStaticKey else { throw ProtocolError("Schlüssel der Gegenseite fehlt") }
            let (send, recv) = try hs.split()
            return SecureLink(stream: stream, send: send, recv: recv, remoteKey: remoteKey, remoteHello: remoteHello, initiator: initiator, handshakeHash: hs.handshakeHash)
        }
    }

    /// Bytes eines Frames auf der Leitung (verschlüsselt, in Stücken) – auch für die Vektor-Tests.
    static func encodeFrame(_ cipher: CipherState, type: UInt8, body: Data) throws -> Data {
        try encodeChunks(cipher, type: type, body: body).reduce(Data(), +)
    }

    /// Die Stücke eines Frames einzeln (je eine Noise-Nachricht mit Längenpräfix).
    static func encodeChunks(_ cipher: CipherState, type: UInt8, body: Data) throws -> [Data] {
        guard body.count + 1 <= maxFrame else { throw ProtocolError("Frame zu groß") }
        let f = Data([type]) + body
        var out = [Data]()
        var offset = 0
        while true {
            let n = min(chunk, f.count - offset)
            let last = offset + n >= f.count
            var plain = Data([last ? 1 : 0])
            plain.append(f.bytes(offset..<(offset + n)))
            out.append(frame(try cipher.encryptWithAd(Data(), plain)))
            offset += n
            if last { break }
        }
        return out
    }

    /// Fortschritt großer Frames (onChunkReceived/onChunkSent in SecureLink.kt): wann zuletzt ein Stück ankam bzw. beim System
    /// war, ohne dass der Frame schon fertig ist – nil = nie. Ein langsamer Tunnel mit einem Frame von mehreren MB gilt so als
    /// lebendig (MeshEngine.keepalive).
    public var lastChunkReceived: Date? { progressLock.withLock { chunkReceivedAt } }
    public var lastChunkSent: Date? { progressLock.withLock { chunkSentAt } }

    private func markChunkSent() {
        progressLock.withLock { chunkSentAt = Date() }
    }

    /// Reiht den Frame ein (in Aufrufreihenfolge, thread-sicher).
    public func send(_ type: UInt8, _ body: Data = Data()) throws {
        writeLock.lock()
        defer { writeLock.unlock() }
        let pieces = try SecureLink.encodeChunks(sendCipher, type: type, body: body)
        for (i, piece) in pieces.enumerated() {
            if i == pieces.count - 1 {
                stream.send(piece)
            } else {
                // Ein volles Stück ist beim System angekommen: Der Frame kommt voran.
                stream.send(piece) { [weak self] in self?.markChunkSent() }
            }
        }
    }

    /// Wie [send]; [onSent] kommt, sobald das letzte Stück beim System ist (Anrufe messen so den Rückstau des Bildes).
    public func send(_ type: UInt8, _ body: Data, onSent: @escaping @Sendable () -> Void) throws {
        writeLock.lock()
        defer { writeLock.unlock() }
        let pieces = try SecureLink.encodeChunks(sendCipher, type: type, body: body)
        for (i, piece) in pieces.enumerated() {
            stream.send(piece) { [weak self] in
                if i == pieces.count - 1 { onSent() } else { self?.markChunkSent() }
            }
        }
    }

    /// Wartet auf den nächsten vollständigen Frame. Nur von einer Aufgabe aufrufen.
    public func receive() async throws -> (type: UInt8, body: Data) {
        var buffer = Data()
        var parts = 0
        while true {
            let plain = try recvCipher.decryptWithAd(Data(), try await SecureLink.readNoiseMessage(stream))
            guard !plain.isEmpty else { throw ProtocolError("Leeres Stück") }
            guard parts < SecureLink.maxParts else { throw ProtocolError("Frame in zu vielen Stücken") }
            parts += 1
            buffer.append(plain.bytes(1..<plain.count))
            guard buffer.count <= SecureLink.maxFrame else { throw ProtocolError("Frame zu groß") }
            if plain[plain.startIndex] & 1 == 1 { break }
            progressLock.withLock { chunkReceivedAt = Date() }
        }
        guard let type = buffer.first else { throw ProtocolError("Frame ohne Typ") }
        return (type, buffer.bytes(1..<buffer.count))
    }

    public func close() {
        stream.close()
    }

    static func frame(_ message: Data) -> Data {
        var out = Data()
        out.appendBigEndian(UInt16(message.count))
        out.append(message)
        return out
    }

    static func readNoiseMessage(_ stream: ByteStream) async throws -> Data {
        let len = Int(try await stream.read(exactly: 2).readBigEndianUInt16(at: 0))
        guard len > 0 else { throw ProtocolError("Leere Noise-Nachricht") }
        return try await stream.read(exactly: len)
    }
}
