import CryptoKit
import Foundation
import Security

public struct CryptoError: Error, CustomStringConvertible, Equatable {
    public let description: String
    public init(_ description: String) { self.description = description }
}

/// Ein X25519-Schlüsselpaar (je 32 Byte) – dieselben Schlüssel wie in der App (crypto/Crypto.kt: KeyPair).
public struct KeyPair: Sendable, Equatable {
    public let privateKey: Data
    public let publicKey: Data

    public static func generate() -> KeyPair {
        // swiftlint:disable:next force_try
        try! fromPrivate(Curve25519.KeyAgreement.PrivateKey().rawRepresentation)
    }

    /// Wie in der App ein beliebiger 32-Byte-Wert: X25519 „klemmt“ den Skalar selbst (RFC 7748), gespeichert wird roh.
    public static func fromPrivate(_ raw: Data) throws -> KeyPair {
        guard raw.count == 32 else { throw CryptoError("X25519-Schlüssel muss 32 Byte lang sein") }
        let key = try Curve25519.KeyAgreement.PrivateKey(rawRepresentation: raw)
        return KeyPair(privateKey: Data(raw), publicKey: key.publicKey.rawRepresentation)
    }

    public var publicHex: String { publicKey.hex }
}

/// Die kryptografischen Grundbausteine (crypto/Crypto.kt) – CryptoKit statt BouncyCastle, Byte für Byte gleich.
public enum Crypto {
    public static func randomBytes(_ count: Int) -> Data {
        var out = Data(count: count)
        let status = out.withUnsafeMutableBytes { SecRandomCopyBytes(kSecRandomDefault, count, $0.baseAddress!) }
        precondition(status == errSecSuccess, "Kein Zufall verfügbar")
        return out
    }

    public static func sha256(_ parts: Data...) -> Data {
        var h = SHA256()
        for p in parts { h.update(data: p) }
        return Data(h.finalize())
    }

    public static func sha512(_ parts: Data...) -> Data {
        var h = SHA512()
        for p in parts { h.update(data: p) }
        return Data(h.finalize())
    }

    public static func hmacSha256(key: Data, _ parts: Data...) -> Data {
        var mac = HMAC<SHA256>(key: SymmetricKey(data: key))
        for p in parts { mac.update(data: p) }
        return Data(mac.finalize())
    }

    /// X25519. Punkte kleiner Ordnung (Ergebnis 0) lehnt es ab – wie BouncyCastle in der App.
    public static func dh(_ privateKey: Data, _ publicKey: Data) throws -> Data {
        guard publicKey.count == 32 else { throw CryptoError("Öffentlicher Schlüssel hat falsche Länge") }
        let shared: Data
        do {
            let priv = try Curve25519.KeyAgreement.PrivateKey(rawRepresentation: privateKey)
            let pub = try Curve25519.KeyAgreement.PublicKey(rawRepresentation: publicKey)
            shared = try priv.sharedSecretFromKeyAgreement(with: pub).withUnsafeBytes { Data($0) }
        } catch {
            throw CryptoError("Ungültiger öffentlicher Schlüssel")
        }
        if shared.allSatisfy({ $0 == 0 }) { throw CryptoError("Ungültiger öffentlicher Schlüssel") }
        return shared
    }

    /// ChaCha20-Poly1305 (IETF, 12-Byte-Nonce); Ausgabe = Chiffretext ‖ 16 Byte MAC wie bei BouncyCastle.
    public static func aeadEncrypt(key: Data, nonce: Data, ad: Data, plaintext: Data) throws -> Data {
        let box = try ChaChaPoly.seal(plaintext, using: SymmetricKey(data: key), nonce: ChaChaPoly.Nonce(data: nonce), authenticating: ad)
        return box.ciphertext + box.tag
    }

    public static func aeadDecrypt(key: Data, nonce: Data, ad: Data, ciphertext: Data) throws -> Data {
        guard ciphertext.count >= 16 else { throw CryptoError("Chiffretext zu kurz") }
        do {
            let box = try ChaChaPoly.SealedBox(
                nonce: ChaChaPoly.Nonce(data: nonce),
                ciphertext: ciphertext.prefix(ciphertext.count - 16),
                tag: ciphertext.suffix(16)
            )
            return try ChaChaPoly.open(box, using: SymmetricKey(data: key), authenticating: ad)
        } catch {
            throw CryptoError("Authentifizierung fehlgeschlagen")
        }
    }

    /// HKDF nach Noise-Spezifikation (Abschnitt 4.3) mit zwei Ausgaben.
    public static func hkdf2(chainingKey: Data, ikm: Data) -> (Data, Data) {
        let temp = hmacSha256(key: chainingKey, ikm)
        let out1 = hmacSha256(key: temp, Data([0x01]))
        let out2 = hmacSha256(key: temp, out1, Data([0x02]))
        return (out1, out2)
    }

    /// Domänengetrennte Ableitung eines 32-Byte-Werts aus einem Geheimnis.
    public static func derive(secret: Data, label: String) -> Data {
        hmacSha256(key: secret, Data(label.utf8))
    }

    public static func constantTimeEquals(_ a: Data, _ b: Data) -> Bool {
        guard a.count == b.count else { return false }
        var diff: UInt8 = 0
        for (x, y) in zip(a, b) { diff |= x ^ y }
        return diff == 0
    }
}

/// Kurz-ID eines Geräts: die ersten 8 Byte von SHA-256 des Schlüssels (data/IdentityStore.kt: shortIdOf) – für mDNS und Logs.
public func shortIdOf(_ publicKey: Data) -> String {
    Crypto.sha256(publicKey).prefix(8).hex
}
