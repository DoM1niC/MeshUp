import Foundation

/// Was Übertragung, Übernahme und „ersetzt“ übersteht (HandoverStore der App): kleine JSON-Dateien in `<Datenordner>/handover` –
/// nie im Backup oder in der Kopplungsdatei, beim Zurücksetzen weg (AccountReset löscht den Datenordner), nach dem
/// Wiederherstellen geleert. Private Schlüssel stehen nie in den Dateien, sondern im Schlüsselbund dieses Geräts:
/// „handover-fresh“ (frischer Geräteschlüssel des bisherigen Hauptgeräts) und „handover-account“ (Kopie des Kontoschlüssels am
/// Zielgerät bzw. für die Übernahme).
///
/// - `out.json` – bisheriges Hauptgerät: Versuch, Ziel, Stand ([Handover.OldPhase]), neue Liste, frischer Geräteschlüssel.
/// - `in.json` – Zielgerät: Kopie des Kontoschlüssels und der neuen Liste, bis das bisherige Hauptgerät bestätigt.
/// - `takeover.json` – Zweitgerät übernimmt: Kontoschlüssel, Grundlage der neuen Liste, bisheriger Geräteschlüssel.
/// - `replaced.json` – dieses Hauptgerät wurde ersetzt (es verbindet sich nicht mehr).
///
/// Den Wechsel der Schlüssel macht [applyIdentity] beim Start, bevor ein Kern sie liest; was danach mit Liste und Einstellungen
/// geschieht, Messenger+Handover.swift.
public final class HandoverStore: @unchecked Sendable {
    /// Bisheriges Hauptgerät.
    struct Outgoing: Codable, Equatable {
        var id: String
        /// Konto A (öffentlich).
        var account: String
        var target: String
        var targetName = ""
        var phase: Handover.OldPhase
        var listBody: String
        var listSig: String
        var version: Int64
        /// Frischer Geräteschlüssel D′ dieses Geräts (öffentlich); der private Teil liegt unter [freshKeyName].
        var newKey: String
        var at: Int64
        /// Push-Adresse des neuen Hauptgeräts (aus STAGED).
        var push: String?
        /// Beim Start: Schlüssel gewechselt bzw. Liste und Einstellungen übernommen.
        var switched = false
        var applied = false
    }

    /// Zielgerät.
    struct Incoming: Codable, Equatable {
        var id: String
        /// Bisheriges Hauptgerät (A) und sein frischer Geräteschlüssel D′ aus der neuen Liste.
        var from: String
        var fromName = ""
        var newKey: String
        /// Bisheriger Geräteschlüssel dieses Geräts (fällt mit der Übernahme weg).
        var previous: String
        var listBody: String
        var listSig: String
        var version: Int64
        var extra: String?
        var push: String?
        var at: Int64
        var committed = false
        var switched = false
    }

    /// Zweitgerät übernimmt (aus einem Backup oder einer unbestätigten Übertragung).
    struct Takeover: Codable, Equatable {
        var account: String
        var previous: String?
        var baseBody: String?
        var baseSig: String?
        var at: Int64
        var switched = false
    }

    /// Ersetzt durch Liste [version] (von wem auch immer überbracht, von A signiert).
    struct Replaced: Codable, Equatable {
        var version: Int64
        var at: Int64
    }

    static let directoryName = "handover"
    static let freshKeyName = "handover-fresh"
    static let accountKeyName = "handover-account"

    let dir: URL
    let secrets: SecretStore
    private let lock = NSLock()

    public init(dataDirectory: URL, secrets: SecretStore) {
        dir = dataDirectory.appendingPathComponent(HandoverStore.directoryName, isDirectory: true)
        self.secrets = secrets
    }

    func outgoing() -> Outgoing? { read("out.json") }
    func saveOutgoing(_ o: Outgoing) throws { try write("out.json", o) }
    /// Mit dem Stand fällt der frische Schlüssel weg (nach dem Wechsel liegt er als Geräteschlüssel im Schlüsselbund).
    func dropOutgoing() {
        remove("out.json")
        try? secrets.delete(HandoverStore.freshKeyName)
    }

    func incoming() -> Incoming? { read("in.json") }
    func saveIncoming(_ i: Incoming) throws { try write("in.json", i) }
    /// [keepKey]: die Kopie des Kontoschlüssels bleibt (sie geht in eine Übernahme über).
    func dropIncoming(keepKey: Bool = false) {
        remove("in.json")
        if !keepKey && takeover() == nil { try? secrets.delete(HandoverStore.accountKeyName) }
    }

    func takeover() -> Takeover? { read("takeover.json") }
    func saveTakeover(_ t: Takeover) throws { try write("takeover.json", t) }
    func dropTakeover() {
        remove("takeover.json")
        if incoming() == nil { try? secrets.delete(HandoverStore.accountKeyName) }
    }

    func replaced() -> Replaced? { read("replaced.json") }
    func saveReplaced(_ r: Replaced) throws { try write("replaced.json", r) }
    func dropReplaced() { remove("replaced.json") }

    func saveFreshKey(_ privateKey: Data) throws { try secrets.write(HandoverStore.freshKeyName, privateKey) }
    func freshKey() -> KeyPair? { (try? secrets.read(HandoverStore.freshKeyName)).flatMap { $0 }.flatMap { try? KeyPair.fromPrivate($0) } }
    func saveAccountKey(_ privateKey: Data) throws { try secrets.write(HandoverStore.accountKeyName, privateKey) }
    func accountKey() -> KeyPair? { (try? secrets.read(HandoverStore.accountKeyName)).flatMap { $0 }.flatMap { try? KeyPair.fromPrivate($0) } }

    /// Beim Start, bevor ein Kern die Schlüssel liest: festgehaltene Rollenwechsel ausführen – Übernahme und abgeschlossene
    /// Übertragung an dieses Gerät (wird Hauptgerät), abgeschlossene Übertragung von diesem Gerät (wird Zweitgerät). Jeder Schritt
    /// lässt sich wiederholen, bricht der Start mittendrin ab (erst den neuen Schlüssel schreiben, dann den alten löschen, dann
    /// festhalten). true = die Rolle hat gewechselt.
    @discardableResult
    public func applyIdentity() -> Bool {
        let identities = IdentityStore(secrets: secrets)
        var changed = false
        if var t = takeover(), !t.switched, let key = accountKey(), key.publicKey.hex == t.account {
            if (try? switchToPrimary(key)) != nil {
                t.switched = true
                try? saveTakeover(t)
                changed = true
            }
        }
        if var i = incoming(), i.committed, !i.switched, let key = accountKey(), key.publicKey.hex == accountOf(i) {
            if (try? switchToPrimary(key)) != nil {
                i.switched = true
                try? saveIncoming(i)
                changed = true
            }
        }
        if var o = outgoing(), o.phase == .committed, !o.switched, let fresh = freshKey(), fresh.publicKey.hex == o.newKey,
           let account = Data(hex: o.account), account.count == 32 {
            if (try? identities.saveSecondary(device: fresh, account: account)) != nil {
                o.switched = true
                try? saveOutgoing(o)
                try? secrets.delete(HandoverStore.freshKeyName)
                changed = true
            }
        }
        return changed
    }

    /// Konto einer Übertragung an dieses Gerät: das bisherige Hauptgerät benutzt A selbst (D0 = A).
    private func accountOf(_ i: Incoming) -> String { i.from }

    /// Hauptgerät werden: A als „identity“, Geräteschlüssel und Kontoeintrag des Zweitgeräts weg, eigenes Postfach neu.
    private func switchToPrimary(_ key: KeyPair) throws {
        try secrets.write(IdentityStore.identityName, key.privateKey)
        try secrets.delete(IdentityStore.deviceName)
        try secrets.delete(IdentityStore.accountName)
        try secrets.delete(IdentityStore.mailboxSecretName)
    }

    /// Alles vergessen (nach dem Wiederherstellen eines Backups gilt nichts davon mehr).
    func clear() {
        lock.withLock { try? FileManager.default.removeItem(at: dir) }
        try? secrets.delete(HandoverStore.freshKeyName)
        try? secrets.delete(HandoverStore.accountKeyName)
    }

    /// Schlüssel im Schlüsselbund vergessen (beim Zurücksetzen, AccountReset – die Dateien liegen im Datenordner).
    public static func forgetKeys(secrets: SecretStore) {
        try? secrets.delete(freshKeyName)
        try? secrets.delete(accountKeyName)
    }

    // ---------------------------------------------------------------- Dateien

    private func read<T: Decodable>(_ name: String) -> T? {
        lock.withLock {
            guard let data = try? Data(contentsOf: dir.appendingPathComponent(name)) else { return nil }
            return try? JSONDecoder().decode(T.self, from: data)
        }
    }

    /// Atomar (erst eine Kopie, dann umbenennen) und nur für dieses Gerät lesbar, sobald es einmal entsperrt war.
    private func write<T: Encodable>(_ name: String, _ value: T) throws {
        try lock.withLock {
            try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
            try JSONEncoder().encode(value).write(to: dir.appendingPathComponent(name),
                                                   options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
        }
    }

    private func remove(_ name: String) {
        lock.withLock { try? FileManager.default.removeItem(at: dir.appendingPathComponent(name)) }
    }
}
