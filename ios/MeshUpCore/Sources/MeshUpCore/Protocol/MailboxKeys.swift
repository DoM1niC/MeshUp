import Foundation

/// Schlüssel des eigenen Postfachs und Ablage-Token für Kontakte (mesh/MailboxRules.kt: MailboxKeys) – aus einem Geheimnis des
/// Geräts ([master], 32 Byte) und dem statischen Schlüssel des Nodes ([nodeKey], aus dem Noise-Handshake). Je Node andere Werte:
/// Was ein Node sieht, nützt bei keinem anderen, und die Kennung verrät den eigenen Schlüssel nicht. Der Node prüft nur das Token
/// (relay/src/mailbox.js, mailboxToken). Gemeinsamer Testvektor mit MailboxKeysTest.kt und relay/test/mailbox.test.js.
public enum MailboxKeys {
    private static let keyLabel = Data("MeshUp-mailbox-key/1".utf8)
    private static let idLabel = Data("MeshUp-mailbox-id/1".utf8)
    private static let labelLabel = Data("MeshUp-mailbox-label/1".utf8)
    private static let tokenLabel = Data("MeshUp-mailbox-token/1".utf8)

    /// Postfach-Schlüssel (32 Byte) – bekommt nur der Node.
    public static func boxKey(master: Data, nodeKey: Data) -> Data { Crypto.hmacSha256(key: master, keyLabel, nodeKey) }

    /// Postfach-Kennung (16 Byte): statt des eigenen Schlüssels.
    public static func boxId(master: Data, nodeKey: Data) -> Data { Crypto.hmacSha256(key: master, idLabel, nodeKey).prefix(16) }

    /// Kennung eines Kontakts in diesem Postfach (16 Byte) – für den Node ein Pseudonym.
    public static func label(master: Data, nodeKey: Data, contact: Data) -> Data {
        Crypto.hmacSha256(key: master, labelLabel, nodeKey, contact).prefix(16)
    }

    /// Ablage-Token zu [label] (16 Byte).
    public static func token(boxKey: Data, label: Data) -> Data { Crypto.hmacSha256(key: boxKey, tokenLabel, label).prefix(16) }

    /// Hinweis für Kontakt [contact] auf das Postfach an [node] – diese Version nimmt dort auch Sammel-Ablagen an (Fan/).
    public static func hint(master: Data, node: String, nodeKey: Data, contact: Data) -> MailboxHint {
        let l = label(master: master, nodeKey: nodeKey, contact: contact)
        return MailboxHint(node: node, id: boxId(master: master, nodeKey: nodeKey), label: l,
                           token: token(boxKey: boxKey(master: master, nodeKey: nodeKey), label: l), shared: true)
    }
}

/// Frame-Typen einer Verbindung (mesh/link/SecureLink.kt: FrameType) – soweit der MVP sie schickt oder liest. Unbekannte
/// ignoriert er, ohne die Verbindung zu trennen (wie ältere Versionen der App).
public enum FrameType {
    public static let ping: UInt8 = 0x01
    public static let pong: UInt8 = 0x02
    public static let envelope: UInt8 = 0x10
    public static let inventory: UInt8 = 0x11
    public static let want: UInt8 = 0x12
    public static let done: UInt8 = 0x13
    public static let profileRequest: UInt8 = 0x20
    public static let profile: UInt8 = 0x21
    public static let about: UInt8 = 0x28
    public static let typing: UInt8 = 0x30
    public static let presence: UInt8 = 0x31
}
