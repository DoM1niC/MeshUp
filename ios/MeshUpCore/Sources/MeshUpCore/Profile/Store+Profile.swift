import Foundation

/// Profil eines Kontakts über den Namen hinaus (in der App Felder an ContactEntity): Info, Prüfsummen der Bilder (hex) und die
/// Push-Adresse, mit der er sich wecken lässt. Das eigene liegt unter dem eigenen Schlüssel. Die Bilder selbst liest
/// [Store.avatar(of:)] bzw. [Store.banner(of:)] – Listen bleiben so leicht.
public struct PeerProfile: Sendable, Equatable {
    public var about = ""
    public var avatarHash: String?
    public var bannerHash: String?
    public var pushEndpoint: String?

    public init() {}
}

extension Store {
    /// Tabelle profiles (läuft mit den Schritten des Bereichs Status, Store.statusMigrations).
    static let profileMigrations: [(name: String, statements: [String])] = [
        ("profile-1", [
            """
            CREATE TABLE IF NOT EXISTS profiles(
              key TEXT PRIMARY KEY, about TEXT NOT NULL DEFAULT '', avatar BLOB, avatar_hash TEXT, banner BLOB, banner_hash TEXT,
              push_endpoint TEXT)
            """,
        ]),
    ]

    public func peerProfile(_ key: String) -> PeerProfile {
        guard let r = (try? db.query("SELECT key, about, avatar_hash, banner_hash, push_endpoint FROM profiles WHERE key = ?", [.text(key)]))?.first else {
            return PeerProfile()
        }
        return Store.peerProfile(r)
    }

    /// Alle gespeicherten Profile (ohne Bilder), je Schlüssel.
    public func peerProfiles() -> [String: PeerProfile] {
        var out = [String: PeerProfile]()
        for r in (try? db.query("SELECT key, about, avatar_hash, banner_hash, push_endpoint FROM profiles")) ?? [] {
            out[r.text("key") ?? ""] = Store.peerProfile(r)
        }
        return out
    }

    private static func peerProfile(_ r: SQLiteDatabase.Row) -> PeerProfile {
        var p = PeerProfile()
        p.about = r.text("about") ?? ""
        p.avatarHash = r.text("avatar_hash")
        p.bannerHash = r.text("banner_hash")
        p.pushEndpoint = r.text("push_endpoint")
        return p
    }

    public func avatar(of key: String) -> Data? {
        (try? db.query("SELECT avatar FROM profiles WHERE key = ?", [.text(key)]))?.first?.blob("avatar")
    }

    public func banner(of key: String) -> Data? {
        (try? db.query("SELECT banner FROM profiles WHERE key = ?", [.text(key)]))?.first?.blob("banner")
    }

    /// Info setzen; true = geändert.
    @discardableResult
    func setAbout(_ key: String, _ about: String) -> Bool {
        guard peerProfile(key).about != about else { return false }
        ensureProfileRow(key)
        try? db.execute("UPDATE profiles SET about = ? WHERE key = ?", [.text(about), .text(key)])
        return true
    }

    /// Profilbild setzen (nil = entfernen) samt Prüfsumme; true = geändert.
    @discardableResult
    func setAvatar(_ key: String, _ jpeg: Data?) -> Bool {
        let hash = jpeg.map { ProfileRules.hash($0).hex }
        guard peerProfile(key).avatarHash != hash else { return false }
        ensureProfileRow(key)
        try? db.execute("UPDATE profiles SET avatar = ?, avatar_hash = ? WHERE key = ?", [jpeg.map { .blob($0) } ?? .null, .optionalText(hash), .text(key)])
        return true
    }

    /// Banner setzen (nil = entfernen) samt Prüfsumme; true = geändert.
    @discardableResult
    func setBanner(_ key: String, _ jpeg: Data?) -> Bool {
        let hash = jpeg.map { ProfileRules.hash($0).hex }
        guard peerProfile(key).bannerHash != hash else { return false }
        ensureProfileRow(key)
        try? db.execute("UPDATE profiles SET banner = ?, banner_hash = ? WHERE key = ?", [jpeg.map { .blob($0) } ?? .null, .optionalText(hash), .text(key)])
        return true
    }

    func setPushEndpoint(_ key: String, _ endpoint: String?) {
        guard peerProfile(key).pushEndpoint != endpoint else { return }
        ensureProfileRow(key)
        try? db.execute("UPDATE profiles SET push_endpoint = ? WHERE key = ?", [.optionalText(endpoint), .text(key)])
    }

    private func ensureProfileRow(_ key: String) {
        try? db.execute("INSERT OR IGNORE INTO profiles(key) VALUES(?)", [.text(key)])
    }
}
