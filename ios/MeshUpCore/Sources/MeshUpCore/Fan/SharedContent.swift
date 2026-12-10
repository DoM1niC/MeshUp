import Foundation

/// Kleiner Inhalt einer Sammel-Ablage (Payload.Shared, docs/plan-sender-keys.md Etappe 1): Verweis auf einen Blob im Postfach –
/// [blob] = Blob-ID (16 Byte), [key] = Schlüssel nur dieses Blobs (32 Byte), [size] = seine Größe; dazu ID und
/// Quittungsgeheimnis des gewöhnlichen Umschlags, den er ersetzt ([replaces], [ack]). Kodiert wie kotlinx: Felder in
/// Deklarationsreihenfolge, die optionalen nur, wenn gesetzt.
public struct SharedPayload: Equatable, Sendable {
    public var blob: Data
    public var key: Data
    public var size: Int
    public var replaces: Data?
    public var ack: Data?

    public init(blob: Data, key: Data, size: Int, replaces: Data? = nil, ack: Data? = nil) {
        self.blob = blob
        self.key = key
        self.size = size
        self.replaces = replaces
        self.ack = ack
    }

    init(_ o: KotlinxObject) throws {
        guard let blob = try o.bytes("blob"), let key = try o.bytes("key") else { throw CBORError("shared: Blob-ID oder Schlüssel fehlt") }
        self.blob = blob
        self.key = key
        guard let size = try o.int("size") else { throw CBORError("shared.size fehlt") }
        self.size = size
        replaces = try o.bytes("replaces")
        ack = try o.bytes("ack")
    }

    func write(_ w: inout CBORWriter) {
        w.text("blob")
        w.bytes(blob)
        w.text("key")
        w.bytes(key)
        w.text("size")
        w.int(Int64(size))
        if let replaces {
            w.text("replaces")
            w.bytes(replaces)
        }
        if let ack {
            w.text("ack")
            w.bytes(ack)
        }
    }
}

/// Inhalt einer Sammel-Ablage (mesh/SharedContent.kt): Der Inhalt (ein kodierter Payload, für alle Empfänger gleich) wird
/// **einmal** verschlüsselt – ChaCha20-Poly1305 mit einem zufälligen Schlüssel nur für diesen Blob, Nonce 0 (der Schlüssel dient
/// genau einmal), zusätzliche Daten „MeshUp-shared/1“. Blob-ID = SHA-256(Blob)[0..16) – so rechnet sie auch der Mesh-Node
/// (relay/src/mailbox.js). Schlüssel, ID und Größe gehen je Empfänger im gewöhnlichen Noise_X-Umschlag mit; der Node sieht nur
/// den Blob und kann ihn weder lesen noch unbemerkt tauschen (der Empfänger prüft die ID aus dem Ende-zu-Ende-Umschlag).
public enum SharedContent {
    private static let ad = Data("MeshUp-shared/1".utf8)
    private static let nonce = Data(count: 12)
    public static let keySize = 32
    public static let idSize = 16

    /// Ein verschlüsselter Inhalt: [id] (16 Byte), [key] (32 Byte), [data] = der Blob.
    public struct Blob: Sendable, Equatable {
        public let id: Data
        public let key: Data
        public let data: Data
    }

    public static func idOf(_ data: Data) -> Data { Crypto.sha256(data).prefix(idSize) }

    /// [inner] (kodierter Payload) einmal verschlüsseln; [key] nur für Testvektoren – sonst immer frisch.
    public static func seal(_ inner: Data, key: Data = Crypto.randomBytes(keySize)) throws -> Blob {
        guard key.count == keySize else { throw CryptoError("Schlüssel der Sammel-Ablage hat falsche Länge") }
        let data = try Crypto.aeadEncrypt(key: key, nonce: nonce, ad: ad, plaintext: inner)
        return Blob(id: idOf(data), key: key, data: data)
    }

    /// Blob [data] zu [shared] öffnen; nil = passt nicht (Größe, Prüfsumme, Schlüssel, manipuliert).
    public static func open(_ shared: SharedPayload, _ data: Data) -> Data? {
        guard shared.key.count == keySize, shared.blob.count == idSize, shared.size == data.count else { return nil }
        guard Crypto.constantTimeEquals(idOf(data), shared.blob) else { return nil }
        return try? Crypto.aeadDecrypt(key: shared.key, nonce: nonce, ad: ad, ciphertext: data)
    }

    /// Inhalt eines geöffneten Blobs: nie wieder eine Sammel-Ablage, eine Mehrgeräte-Hülle oder ein Inhalt nur zwischen eigenen
    /// Geräten – sonst nil (verwerfen). Unlesbares (Typ einer späteren Version) ebenso.
    public static func innerOf(_ bytes: Data) -> Payload? {
        guard let p = try? Payload.decode(bytes) else { return nil }
        switch p {
        case .shared, .multiDevice, .unknown: return nil
        case .device(.fromDevice): return nil
        default: return p
        }
    }

    /// Inhalt im Umschlag an ein Gerät: Blob-Angaben und der gewöhnliche Umschlag [replaces] samt Quittungsgeheimnis [ack].
    public static func pointer(_ blob: Blob, replaces: Data, ack: Data) -> SharedPayload {
        SharedPayload(blob: blob.id, key: blob.key, size: blob.data.count, replaces: replaces, ack: ack)
    }
}
