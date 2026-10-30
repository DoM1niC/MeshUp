import CryptoKit
import Foundation

/// XEdDSA nach der Signal-Spezifikation (crypto/XEdDSA.kt): Signaturen mit dem vorhandenen X25519-Identitätsschlüssel, ohne
/// zweites Schlüsselpaar. Geprüft wird wie Ed25519 mit dem aus dem Montgomery-u umgerechneten Edwards-Punkt (Vorzeichenbit 0) –
/// das übernimmt CryptoKit. Signiert wird mit [Ed25519Math] (konstante Zeit in der Punktrechnung).
///
/// Der MVP selbst signiert nichts (Gerätelisten, Notruf und Gruppenstände kommen später); Signieren und Prüfen sind aber gegen
/// die Vektoren aus XEdDSA.kt getestet, damit diese Funktionen nur noch eingesetzt werden müssen.
public enum XEdDSA {
    public static let signatureSize = 64

    /// hash1 der Spezifikation: 2^256 − 2 als 32 Byte Little Endian vor den Daten.
    private static let hash1Prefix = Data([0xfe] + Array(repeating: 0xff, count: 31))

    /// Fester Skalar für die Prüfung auf kleine Ordnung – kein Geheimnis (wie in der App).
    private static let smallOrderProbe = Data(repeating: 0x55, count: 32)

    /// Signiert [message] mit dem privaten X25519-Schlüssel; [random] = 64 Byte frischer Zufall.
    public static func sign(privateKey: Data, message: Data, random: Data = Crypto.randomBytes(64)) throws -> Data {
        guard privateKey.count == 32 else { throw CryptoError("X25519-Schlüssel muss 32 Byte lang sein") }
        guard random.count == 64 else { throw CryptoError("64 Byte Zufall nötig") }
        // Wie X25519 selbst: Der Skalar ist der „geklemmte“ private Schlüssel.
        var k = Data(privateKey)
        k[0] &= 248
        k[31] = (k[31] & 127) | 64
        let k0 = Ed25519Math.reduce(bytes: k)
        let e = Ed25519Math.encode(Ed25519Math.multiplyBase(k0))
        // Der öffentliche Edwards-Schlüssel hat immer Vorzeichenbit 0; sonst rechnet man mit −k.
        let negative = e[31] & 0x80 != 0
        var a = negative ? Ed25519Math.negate(k0) : k0
        var publicKey = e
        publicKey[31] &= 0x7f
        let r = Ed25519Math.reduce(bytes: Crypto.sha512(hash1Prefix, a, message, random))
        let rPoint = Ed25519Math.encode(Ed25519Math.multiplyBase(r))
        let h = Ed25519Math.reduce(bytes: Crypto.sha512(rPoint, publicKey, message))
        let s = Ed25519Math.mulAdd(r: r, h: h, a: a)
        a.wipe()
        k.wipe()
        return rPoint + s
    }

    /// Prüft eine XEdDSA-Signatur gegen den öffentlichen X25519-Schlüssel. Schlüssel kleiner Ordnung lehnt sie ab: Zu ihnen
    /// passt fast jede Signatur.
    public static func verify(publicKey: Data, message: Data, signature: Data) -> Bool {
        guard publicKey.count == 32, signature.count == signatureSize else { return false }
        if hasSmallOrder(publicKey) { return false }
        guard let edwards = edwardsKey(publicKey),
              let key = try? Curve25519.Signing.PublicKey(rawRepresentation: edwards) else { return false }
        return key.isValidSignature(signature, for: message)
    }

    /// Punkt kleiner Ordnung? X25519 mit einem (geklemmten, durch 8 teilbaren) Skalar ergibt genau dann 0.
    static func hasSmallOrder(_ montgomery: Data) -> Bool {
        (try? Crypto.dh(smallOrderProbe, montgomery)) == nil
    }

    /// Öffentlicher Edwards-Schlüssel zum Montgomery-u: y = (u − 1)/(u + 1), Vorzeichenbit 0. nil, wenn u nicht kanonisch ist
    /// oder es keinen Punkt gibt.
    public static func edwardsKey(_ montgomery: Data) -> Data? {
        guard montgomery.count == 32 else { return nil }
        // Wie bei X25519 zählt das oberste Bit nicht.
        var m = Data(montgomery)
        m[31] &= 0x7f
        let u = Ed25519Math.unpack(m)
        // Kanonisch heißt u < p: dann ergibt das Zurückschreiben dieselben Bytes.
        guard Ed25519Math.pack(u) == m else { return nil }
        let denominator = Ed25519Math.add(u, Ed25519Math.one)
        if Ed25519Math.pack(denominator).allSatisfy({ $0 == 0 }) { return nil }
        let y = Ed25519Math.mul(Ed25519Math.sub(u, Ed25519Math.one), Ed25519Math.invert(denominator))
        return Ed25519Math.pack(y)
    }
}
