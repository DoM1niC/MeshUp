import Foundation

/// Konto und Gerät (data/LocalIdentity.kt der App): Auf dem einzigen bzw. ersten Gerät ist beides derselbe Schlüssel (D0 = A,
/// Schlüsselbund-Eintrag „identity“). Ein Zweitgerät hat einen eigenen Geräteschlüssel D („device“) und kennt das Konto A nur
/// öffentlich („account“) – es kann keine Geräteliste signieren, steht aber samt eigener Zustimmung (proof) in der Liste des
/// Kontos und nennt A im Hello. Im Kern: [Messenger.myKey] = Konto, [Messenger.myDevice] = Gerät (identity).
extension IdentityStore {
    /// Zweitgerät: Geräteschlüssel und Konto (Hex); nil = kein Zweitgerät.
    public func loadSecondary() throws -> (device: KeyPair, account: String)? {
        guard let raw = try secrets.read(IdentityStore.deviceName), let account = try secrets.read(IdentityStore.accountName) else { return nil }
        guard account.count == 32 else { throw ProtocolError("Kontoschlüssel des Zweitgeräts ungültig") }
        let device = try KeyPair.fromPrivate(raw)
        guard device.publicKey != account else { throw ProtocolError("Zweitgerät mit dem Kontoschlüssel") }
        return (device, account.hex)
    }

    /// Als Zweitgerät von [account] mit [device] einrichten (nach dem Koppeln): eine frühere eigene Identität fällt weg, ebenso das
    /// Postfach-Geheimnis (das Gerät richtet ein eigenes Postfach ein).
    public func saveSecondary(device: KeyPair, account: Data) throws {
        precondition(account.count == 32 && account != device.publicKey)
        try secrets.write(IdentityStore.deviceName, device.privateKey)
        try secrets.write(IdentityStore.accountName, account)
        try secrets.delete(IdentityStore.identityName)
        try secrets.delete(IdentityStore.mailboxSecretName)
    }
}

extension Messenger {
    /// Kern aus [secrets]: als Zweitgerät (Geräteschlüssel und Konto), sonst als Hauptgerät; nil = noch keine Identität.
    static func openIdentity(_ identities: IdentityStore, configuration: MessengerConfiguration) throws -> Messenger? {
        if let secondary = try identities.loadSecondary() {
            return try Messenger(identity: secondary.device, account: secondary.account, mailboxSecret: try identities.mailboxSecret(),
                                 configuration: configuration)
        }
        guard let keys = try identities.load() else { return nil }
        return try Messenger(identity: keys, mailboxSecret: try identities.mailboxSecret(), configuration: configuration)
    }
}
