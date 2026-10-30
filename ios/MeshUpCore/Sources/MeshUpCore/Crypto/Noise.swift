import Foundation

/*
 * Noise Protocol Framework (Revision 34), Suite 25519_ChaChaPoly_SHA256 – wie crypto/Noise.kt in der App.
 * https://noiseprotocol.org/noise.html
 *
 * Zwei Muster:
 *  - XX für Verbindungen zwischen zwei Geräten und zum Mesh-Node (beide Seiten lernen und authentifizieren den statischen
 *    Schlüssel der Gegenseite),
 *  - X für Nachrichten-Umschläge (Einweg-Nachricht an einen bekannten Empfänger, Absender authentifiziert).
 *
 * Geprüft gegen die cacophony-Testvektoren (relay/test/noise_xx_vector.json) und die Vektoren aus Noise.kt
 * (relay/test/vectors/kotlin.json, noiseX und secureLink).
 */

public final class CipherState: @unchecked Sendable {
    private var k: Data?
    private var n: UInt64 = 0

    public init(key: Data? = nil) {
        k = key
    }

    public var hasKey: Bool { k != nil }

    func initializeKey(_ key: Data?) {
        k = key
        n = 0
    }

    public func encryptWithAd(_ ad: Data, _ plaintext: Data) throws -> Data {
        guard let key = k else { return plaintext }
        try checkNonce()
        let out = try Crypto.aeadEncrypt(key: key, nonce: nonce(n), ad: ad, plaintext: plaintext)
        n += 1
        return out
    }

    public func decryptWithAd(_ ad: Data, _ ciphertext: Data) throws -> Data {
        guard let key = k else { return ciphertext }
        try checkNonce()
        // Der Zähler steigt nur bei Erfolg (Spezifikation 5.1).
        let out = try Crypto.aeadDecrypt(key: key, nonce: nonce(n), ad: ad, ciphertext: ciphertext)
        n += 1
        return out
    }

    private func checkNonce() throws {
        // Wie in der App: Long.MAX_VALUE ist die Grenze (die Spezifikation erlaubt bis 2^64 − 2).
        if n == UInt64(Int64.max) { throw CryptoError("Nonce erschöpft") }
    }

    /// 32 Bit Nullen + 64-Bit-Zähler little-endian.
    private func nonce(_ counter: UInt64) -> Data {
        var out = Data(count: 12)
        var c = counter
        for i in 4..<12 {
            out[i] = UInt8(c & 0xff)
            c >>= 8
        }
        return out
    }
}

final class SymmetricState {
    private let cipher = CipherState()
    private var ck: Data
    private(set) var h: Data

    init(protocolName: String) {
        let name = Data(protocolName.utf8)
        h = name.count <= 32 ? name + Data(count: 32 - name.count) : Crypto.sha256(name)
        ck = h
    }

    var hasKey: Bool { cipher.hasKey }

    func mixKey(_ ikm: Data) {
        let (newCk, tempK) = Crypto.hkdf2(chainingKey: ck, ikm: ikm)
        ck = newCk
        cipher.initializeKey(tempK)
    }

    func mixHash(_ data: Data) {
        h = Crypto.sha256(h, data)
    }

    func encryptAndHash(_ plaintext: Data) throws -> Data {
        let out = try cipher.encryptWithAd(h, plaintext)
        mixHash(out)
        return out
    }

    func decryptAndHash(_ ciphertext: Data) throws -> Data {
        let out = try cipher.decryptWithAd(h, ciphertext)
        mixHash(ciphertext)
        return out
    }

    func split() -> (CipherState, CipherState) {
        let (k1, k2) = Crypto.hkdf2(chainingKey: ck, ikm: Data())
        return (CipherState(key: k1), CipherState(key: k2))
    }
}

public enum NoiseToken: Sendable { case e, s, ee, es, se, ss }

public struct HandshakePattern: Sendable {
    public let name: String
    let initiatorPreMessage: [NoiseToken]
    let responderPreMessage: [NoiseToken]
    let messages: [[NoiseToken]]

    public static let xx = HandshakePattern(
        name: "XX",
        initiatorPreMessage: [],
        responderPreMessage: [],
        messages: [[.e], [.e, .ee, .s, .es], [.s, .se]]
    )

    public static let x = HandshakePattern(
        name: "X",
        initiatorPreMessage: [],
        responderPreMessage: [.s],
        messages: [[.e, .es, .s, .ss]]
    )
}

/// Ein Noise-Handshake. [ephemeral] lässt sich für Tests (und für die Umschlag-Quittung) von außen vorgeben.
public final class HandshakeState {
    private let pattern: HandshakePattern
    public let initiator: Bool
    private let localStatic: KeyPair?
    private let symmetric: SymmetricState
    private var e: KeyPair?
    private var rs: Data?
    private var re: Data?
    private var index = 0

    public var remoteStaticKey: Data? { rs }
    public var handshakeHash: Data { symmetric.h }
    public var isFinished: Bool { index >= pattern.messages.count }
    public var isMyTurn: Bool { !isFinished && (index % 2 == 0) == initiator }

    public init(
        pattern: HandshakePattern,
        initiator: Bool,
        prologue: Data,
        localStatic: KeyPair?,
        ephemeral: KeyPair? = nil,
        remoteStatic: Data? = nil
    ) throws {
        self.pattern = pattern
        self.initiator = initiator
        self.localStatic = localStatic
        self.e = ephemeral
        self.rs = remoteStatic
        symmetric = SymmetricState(protocolName: "Noise_\(pattern.name)_25519_ChaChaPoly_SHA256")
        symmetric.mixHash(prologue)
        for t in pattern.initiatorPreMessage { try mixPreMessage(t, initiatorSide: true) }
        for t in pattern.responderPreMessage { try mixPreMessage(t, initiatorSide: false) }
    }

    private func mixPreMessage(_ token: NoiseToken, initiatorSide: Bool) throws {
        let mine = initiatorSide == initiator
        let key: Data?
        switch token {
        case .s: key = mine ? localStatic?.publicKey : rs
        case .e: key = mine ? e?.publicKey : re
        default: throw CryptoError("Ungültiges Token in Vorab-Nachricht")
        }
        guard let key else { throw CryptoError("Schlüssel für Vorab-Nachricht fehlt") }
        symmetric.mixHash(key)
    }

    public func writeMessage(_ payload: Data = Data()) throws -> Data {
        guard isMyTurn else { throw CryptoError("Nicht an der Reihe") }
        var out = Data()
        for token in pattern.messages[index] {
            switch token {
            case .e:
                let eph = e ?? KeyPair.generate()
                e = eph
                out.append(eph.publicKey)
                symmetric.mixHash(eph.publicKey)
            case .s:
                guard let s = localStatic else { throw CryptoError("Eigener Schlüssel fehlt") }
                out.append(try symmetric.encryptAndHash(s.publicKey))
            default:
                try mixDh(token)
            }
        }
        out.append(try symmetric.encryptAndHash(payload))
        index += 1
        return out
    }

    public func readMessage(_ message: Data) throws -> Data {
        guard !isFinished, !isMyTurn else { throw CryptoError("Keine Nachricht erwartet") }
        let bytes = Data(message)
        var pos = 0
        func take(_ n: Int) throws -> Data {
            guard pos + n <= bytes.count else { throw CryptoError("Handshake-Nachricht zu kurz") }
            defer { pos += n }
            return bytes.bytes(pos..<(pos + n))
        }
        for token in pattern.messages[index] {
            switch token {
            case .e:
                let remote = try take(32)
                re = remote
                symmetric.mixHash(remote)
            case .s:
                let len = symmetric.hasKey ? 48 : 32
                rs = try symmetric.decryptAndHash(try take(len))
            default:
                try mixDh(token)
            }
        }
        let payload = try symmetric.decryptAndHash(bytes.bytes(pos..<bytes.count))
        index += 1
        return payload
    }

    private func mixDh(_ token: NoiseToken) throws {
        func need<T>(_ v: T?) throws -> T {
            guard let v else { throw CryptoError("Schlüssel für DH fehlt") }
            return v
        }
        let dh: Data
        switch token {
        case .ee: dh = try Crypto.dh(try need(e).privateKey, try need(re))
        case .es: dh = initiator ? try Crypto.dh(try need(e).privateKey, try need(rs)) : try Crypto.dh(try need(localStatic).privateKey, try need(re))
        case .se: dh = initiator ? try Crypto.dh(try need(localStatic).privateKey, try need(re)) : try Crypto.dh(try need(e).privateKey, try need(rs))
        case .ss: dh = try Crypto.dh(try need(localStatic).privateKey, try need(rs))
        default: throw CryptoError("kein DH-Token")
        }
        symmetric.mixKey(dh)
    }

    /// Liefert (Senden, Empfangen) aus Sicht dieser Seite.
    public func split() throws -> (send: CipherState, receive: CipherState) {
        guard isFinished else { throw CryptoError("Handshake nicht abgeschlossen") }
        let (c1, c2) = symmetric.split()
        return initiator ? (c1, c2) : (c2, c1)
    }
}
