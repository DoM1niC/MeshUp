import Foundation
import Security

/// Ablage für Geheimnisse: der private Identitätsschlüssel und das Geheimnis des Postfachs. Auf dem Gerät der Schlüsselbund
/// ([KeychainSecretStore]), in Tests der Speicher ([MemorySecretStore]).
public protocol SecretStore: Sendable {
    func read(_ name: String) throws -> Data?
    func write(_ name: String, _ value: Data) throws
    func delete(_ name: String) throws
}

public struct SecretStoreError: Error, CustomStringConvertible {
    public let status: OSStatus
    public let description: String
}

/// Schlüsselbund von iOS: nur auf diesem Gerät (kein iCloud-Schlüsselbund, nicht in Backups auf andere Geräte) und erst nach
/// dem ersten Entsperren lesbar – wie der Android-Keystore, der den Schlüssel der Identität nie herausgibt. Der Secure Enclave
/// kennt kein X25519, deshalb liegt der Schlüssel selbst (32 Byte) verschlüsselt im Schlüsselbund.
///
/// [accessGroup]: gemeinsame Zugriffsgruppe von App und Erweiterungen (Notification Service, Teilen) – „<Team-ID>.<Name>“ aus
/// den Entitlements. Fehlt die Berechtigung (Simulator ohne Team, mit fremder Apple-ID neu signiert), gilt die Standardgruppe
/// der App; Lesen sucht immer in allen Gruppen, die die App sehen darf.
public struct KeychainSecretStore: SecretStore {
    private let service: String
    private let accessGroup: String?

    public init(service: String = "eu.threedns.meshup.ios", accessGroup: String? = nil) {
        self.service = service
        self.accessGroup = accessGroup?.isEmpty == false ? accessGroup : nil
    }

    private func query(_ name: String) -> [String: Any] {
        [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
            kSecAttrAccount as String: name,
        ]
    }

    public func read(_ name: String) throws -> Data? {
        var q = query(name)
        q[kSecReturnData as String] = true
        q[kSecMatchLimit as String] = kSecMatchLimitOne
        var out: CFTypeRef?
        let status = SecItemCopyMatching(q as CFDictionary, &out)
        if status == errSecItemNotFound { return nil }
        guard status == errSecSuccess else { throw SecretStoreError(status: status, description: "Schlüsselbund nicht lesbar (\(status))") }
        return out as? Data
    }

    public func write(_ name: String, _ value: Data) throws {
        let update = SecItemUpdate(query(name) as CFDictionary, [kSecValueData as String: value] as CFDictionary)
        if update == errSecSuccess { return }
        guard update == errSecItemNotFound else { throw SecretStoreError(status: update, description: "Schlüsselbund nicht beschreibbar (\(update))") }
        var q = query(name)
        q[kSecValueData as String] = value
        q[kSecAttrAccessible as String] = kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
        if let accessGroup {
            var shared = q
            shared[kSecAttrAccessGroup as String] = accessGroup
            let status = SecItemAdd(shared as CFDictionary, nil)
            if status == errSecSuccess { return }
            guard status == errSecMissingEntitlement else { throw SecretStoreError(status: status, description: "Schlüsselbund nicht beschreibbar (\(status))") }
        }
        let status = SecItemAdd(q as CFDictionary, nil)
        guard status == errSecSuccess else { throw SecretStoreError(status: status, description: "Schlüsselbund nicht beschreibbar (\(status))") }
    }

    /// Einträge umbenennen statt löschen (IdentityStore.setAside der App): Ein unlesbarer Schlüssel bleibt erhalten, ist aber aus dem Weg.
    public func setAside(_ names: [String]) throws {
        for name in names {
            try delete(name + ".aside")
            let status = SecItemUpdate(query(name) as CFDictionary, [kSecAttrAccount as String: name + ".aside"] as CFDictionary)
            guard status == errSecSuccess || status == errSecItemNotFound else {
                throw SecretStoreError(status: status, description: "Schlüsselbund nicht beschreibbar (\(status))")
            }
        }
    }

    public func delete(_ name: String) throws {
        let status = SecItemDelete(query(name) as CFDictionary)
        guard status == errSecSuccess || status == errSecItemNotFound else {
            throw SecretStoreError(status: status, description: "Schlüsselbund: Löschen fehlgeschlagen (\(status))")
        }
    }

    /// Einträge aus der Standardgruppe der App in die gemeinsame [accessGroup] verschieben (einmal nach dem Update, damit die
    /// Erweiterungen sie lesen können). Ohne Berechtigung bleibt alles, wo es ist.
    public func adoptAccessGroup(_ names: [String]) {
        guard let accessGroup else { return }
        for name in names {
            var q = query(name)
            q[kSecReturnAttributes as String] = true
            q[kSecMatchLimit as String] = kSecMatchLimitOne
            var out: CFTypeRef?
            guard SecItemCopyMatching(q as CFDictionary, &out) == errSecSuccess,
                  let attributes = out as? [String: Any], attributes[kSecAttrAccessGroup as String] as? String != accessGroup else { continue }
            _ = SecItemUpdate(query(name) as CFDictionary, [kSecAttrAccessGroup as String: accessGroup] as CFDictionary)
        }
    }
}

/// Nur für Tests: Geheimnisse im Speicher.
public final class MemorySecretStore: SecretStore, @unchecked Sendable {
    private let lock = NSLock()
    private var values = [String: Data]()

    public init() {}

    public func read(_ name: String) throws -> Data? { lock.withLock { values[name] } }
    public func write(_ name: String, _ value: Data) throws { lock.withLock { values[name] = value } }
    public func delete(_ name: String) throws { _ = lock.withLock { values.removeValue(forKey: name) } }
}

/// Die eigene Identität: ein X25519-Schlüsselpaar wie in der App (data/IdentityStore.kt), dazu das Geheimnis des Postfachs
/// (mesh/Mailbox.kt: secret). Eine vorhandene, aber unlesbare Identität wird nie still ersetzt – dann scheitert [load].
public struct IdentityStore: Sendable {
    static let identityName = "identity"
    static let mailboxSecretName = "mailbox-secret"
    /// Zweitgerät (Devices/Pairing/SecondaryIdentity.swift): eigener Geräteschlüssel und öffentlicher Kontoschlüssel.
    static let deviceName = "device"
    static let accountName = "account"
    /// Alle Namen, die die Identität im Schlüsselbund belegt.
    public static let names = [identityName, mailboxSecretName, deviceName, accountName]
    let secrets: SecretStore

    public init(secrets: SecretStore) {
        self.secrets = secrets
    }

    /// nil = es gibt noch keine (erster Start).
    public func load() throws -> KeyPair? {
        guard let raw = try secrets.read(IdentityStore.identityName) else { return nil }
        return try KeyPair.fromPrivate(raw)
    }

    /// Neue Identität anlegen – nur, wenn es keine gibt.
    public func create() throws -> KeyPair {
        if let existing = try load() { return existing }
        let keys = KeyPair.generate()
        try secrets.write(IdentityStore.identityName, keys.privateKey)
        return keys
    }

    /// Geheimnis dieses Geräts für Postfach-Kennung, -Schlüssel und Token (32 Byte); beim ersten Gebrauch erzeugt.
    public func mailboxSecret() throws -> Data {
        if let s = try secrets.read(IdentityStore.mailboxSecretName), s.count == 32 { return s }
        let s = Crypto.randomBytes(32)
        try secrets.write(IdentityStore.mailboxSecretName, s)
        return s
    }

    /// „Neu beginnen“: Identität und Postfach-Geheimnis löschen.
    public func reset() throws {
        try secrets.delete(IdentityStore.identityName)
        try secrets.delete(IdentityStore.mailboxSecretName)
        try secrets.delete(IdentityStore.deviceName)
        try secrets.delete(IdentityStore.accountName)
    }
}
