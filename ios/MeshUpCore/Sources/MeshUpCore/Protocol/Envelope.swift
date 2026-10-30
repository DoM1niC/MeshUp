import Foundation

public struct ProtocolError: Error, CustomStringConvertible, Equatable {
    public let description: String
    public init(_ description: String) { self.description = description }
}

/// Ein Umschlag ist die Einheit, die durch das Mesh wandert (mesh/protocol/Envelope.kt). Weiterleitende sehen nur den Kopf:
/// ID, Empfänger-Tag, Quittungs-Hash und Zeiten. Absender und Inhalt stecken in einer Noise_X-Nachricht an den statischen
/// Schlüssel des Empfängers.
///
/// Aufbau (Big Endian):
///   version(1) | id(16) | tag(16) | ackHash(16) | createdAt(8) | expiresAt(8) | hops(1) | body
///
/// Der Kopf ohne hops geht als Prolog in den Noise-Handshake ein und ist damit gegen Austausch geschützt.
public struct Envelope: Equatable, Sendable {
    public static let version: UInt8 = 1
    public static let idSize = 16
    public static let tagSize = 16
    public static let headerSize = 1 + idSize + tagSize + 16 + 8 + 8 + 1
    /// Obergrenze für einen kompletten Umschlag.
    public static let maxSize = 768 * 1024
    /// Gültigkeit eigener Umschläge (MeshEngine.ENVELOPE_TTL_MS).
    public static let ttlMs: Int64 = 14 * 24 * 3600 * 1000

    private static let prologueLabel = Data("MeshUp-envelope/1".utf8)

    public let id: Data
    public let tag: Data
    public let ackHash: Data
    public let createdAt: Int64
    public let expiresAt: Int64
    public var hops: Int
    public let body: Data

    public var size: Int { Envelope.headerSize + body.count }
    public var idHex: String { id.hex }

    public func encode() -> Data {
        var out = Data(capacity: size)
        out.append(Envelope.version)
        out.append(id)
        out.append(tag)
        out.append(ackHash)
        out.appendBigEndian(createdAt)
        out.appendBigEndian(expiresAt)
        out.append(UInt8(max(0, min(255, hops))))
        out.append(body)
        return out
    }

    public func withHops(_ newHops: Int) -> Envelope {
        var e = self
        e.hops = newHops
        return e
    }

    func prologue() -> Data { Envelope.prologue(id: id, tag: tag, ackHash: ackHash, createdAt: createdAt, expiresAt: expiresAt) }

    public static func decode(_ data: Data) throws -> Envelope {
        let bytes = Data(data)
        guard bytes.count >= headerSize + 48, bytes.count <= maxSize else { throw ProtocolError("Umschlaggröße ungültig") }
        guard bytes[0] == version else { throw ProtocolError("Unbekannte Umschlagversion") }
        return Envelope(
            id: bytes.bytes(1..<17),
            tag: bytes.bytes(17..<33),
            ackHash: bytes.bytes(33..<49),
            createdAt: bytes.readBigEndianInt64(at: 49),
            expiresAt: bytes.readBigEndianInt64(at: 57),
            hops: Int(bytes[65]),
            body: bytes.bytes(headerSize..<bytes.count)
        )
    }

    static func prologue(id: Data, tag: Data, ackHash: Data, createdAt: Int64, expiresAt: Int64) -> Data {
        var out = prologueLabel
        out.append(id)
        out.append(tag)
        out.append(ackHash)
        out.appendBigEndian(createdAt)
        out.appendBigEndian(expiresAt)
        return out
    }
}

public struct SealedEnvelope: Sendable {
    public let envelope: Envelope
    public let ackSecret: Data
}

public struct OpenedEnvelope: Sendable {
    public let senderKey: Data
    public let payload: Data
    public let ackSecret: Data
}

/// Versiegeln und Öffnen von Umschlägen (EnvelopeCrypto in der App).
public enum EnvelopeCrypto {
    private static let tagLabel = Data("MeshUp-tag/1".utf8)
    private static let idLabel = Data("MeshUp-id/1".utf8)
    private static let ackLabel = "MeshUp-ack/1"
    private static let padBlock = 128

    /// Noise_X: Ephemeral (32), verschlüsselter statischer Schlüssel (32 + 16 MAC) und MAC des Inhalts (16).
    private static let noiseOverhead = 32 + 48 + 16

    /// Größe des fertigen Umschlags für einen Inhalt von [payloadSize] Byte – samt Längenfeld und Auffüllen.
    public static func sealedSize(_ payloadSize: Int) -> Int { Envelope.headerSize + noiseOverhead + paddedSize(payloadSize) }

    /// Routing-Tag eines Empfängers: aus dem öffentlichen Schlüssel ableitbar, verrät ihn aber nicht direkt.
    public static func tagFor(_ publicKey: Data) -> Data { Crypto.sha256(tagLabel, publicKey).prefix(Envelope.tagSize) }

    public static func ackHashOf(_ ackSecret: Data) -> Data { Crypto.sha256(ackSecret).prefix(16) }

    public static func verifyAck(_ envelopeAckHash: Data, _ ackSecret: Data) -> Bool {
        ackSecret.count == 32 && Crypto.constantTimeEquals(ackHashOf(ackSecret), envelopeAckHash)
    }

    /// [ephemeral] nur für Testvektoren – sonst immer frisch.
    public static func seal(
        sender: KeyPair,
        recipientKey: Data,
        payload: Data,
        createdAt: Int64,
        ttlMs: Int64 = Envelope.ttlMs,
        ephemeral: KeyPair = KeyPair.generate()
    ) throws -> SealedEnvelope {
        // Das Quittungsgeheimnis kennen nur Absender und Empfänger. Der Empfänger veröffentlicht es nach dem Öffnen;
        // Weiterleitende prüfen es gegen ackHash und dürfen den Umschlag dann verwerfen.
        let ackSecret = Crypto.derive(secret: try Crypto.dh(ephemeral.privateKey, recipientKey), label: ackLabel)
        let ackHash = ackHashOf(ackSecret)
        let tag = tagFor(recipientKey)
        let expiresAt = createdAt + ttlMs
        // Die ID hängt am Inhalt (u. a. am frischen Ephemeral): niemand kann einen anderen Umschlag mit derselben ID, aber
        // eigenem Quittungs-Hash unterschieben.
        let id = idOf(tag: tag, ackHash: ackHash, createdAt: createdAt, expiresAt: expiresAt, ephemeralPublic: ephemeral.publicKey)
        let handshake = try HandshakeState(
            pattern: .x,
            initiator: true,
            prologue: Envelope.prologue(id: id, tag: tag, ackHash: ackHash, createdAt: createdAt, expiresAt: expiresAt),
            localStatic: sender,
            ephemeral: ephemeral,
            remoteStatic: recipientKey
        )
        let body = try handshake.writeMessage(pad(payload))
        let envelope = Envelope(id: id, tag: tag, ackHash: ackHash, createdAt: createdAt, expiresAt: expiresAt, hops: 0, body: body)
        guard envelope.size <= Envelope.maxSize else { throw ProtocolError("Nachricht zu groß") }
        return SealedEnvelope(envelope: envelope, ackSecret: ackSecret)
    }

    public static func idOf(tag: Data, ackHash: Data, createdAt: Int64, expiresAt: Int64, ephemeralPublic: Data) -> Data {
        var times = Data()
        times.appendBigEndian(createdAt)
        times.appendBigEndian(expiresAt)
        return Crypto.sha256(idLabel, tag, ackHash, times, ephemeralPublic).prefix(Envelope.idSize)
    }

    /// Prüft, ob die ID zum Inhalt passt – Weiterleitende verwerfen sonst den Umschlag.
    public static func hasValidId(_ envelope: Envelope) -> Bool {
        guard envelope.body.count >= 32 else { return false }
        let expected = idOf(
            tag: envelope.tag, ackHash: envelope.ackHash, createdAt: envelope.createdAt, expiresAt: envelope.expiresAt,
            ephemeralPublic: envelope.body.prefix(32)
        )
        return Crypto.constantTimeEquals(expected, envelope.id)
    }

    public static func open(_ me: KeyPair, _ envelope: Envelope) throws -> OpenedEnvelope {
        guard hasValidId(envelope) else { throw CryptoError("Umschlag-ID passt nicht zum Inhalt") }
        let handshake = try HandshakeState(pattern: .x, initiator: false, prologue: envelope.prologue(), localStatic: me)
        let padded = try handshake.readMessage(envelope.body)
        guard let sender = handshake.remoteStaticKey else { throw CryptoError("Absender fehlt") }
        let ackSecret = Crypto.derive(secret: try Crypto.dh(me.privateKey, envelope.body.prefix(32)), label: ackLabel)
        guard verifyAck(envelope.ackHash, ackSecret) else { throw CryptoError("Quittungs-Hash passt nicht") }
        return OpenedEnvelope(senderKey: sender, payload: try unpad(padded), ackSecret: ackSecret)
    }

    /// Länge voranstellen und auf ein Vielfaches von 128 Byte auffüllen, damit Größen weniger verraten.
    private static func pad(_ data: Data) -> Data {
        var out = Data()
        out.appendBigEndian(UInt32(data.count))
        out.append(data)
        out.append(Data(count: paddedSize(data.count) - out.count))
        return out
    }

    private static func paddedSize(_ size: Int) -> Int { ((4 + size + padBlock - 1) / padBlock) * padBlock }

    private static func unpad(_ padded: Data) throws -> Data {
        guard padded.count >= 4 else { throw ProtocolError("Inhalt zu kurz") }
        let len = Int(Int32(bitPattern: padded.readBigEndianUInt32(at: 0)))
        guard len >= 0, len <= padded.count - 4 else { throw ProtocolError("Inhaltslänge ungültig") }
        return padded.bytes(4..<(4 + len))
    }
}
