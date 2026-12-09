import Foundation

extension Store {
    /// Zuletzt übernommene Liste von [account] – erneut geprüft, wie gespeichert.
    func deviceList(_ account: String) -> VerifiedDeviceList? {
        guard let row = (try? db.query("SELECT body, sig FROM device_lists WHERE account = ?", [.text(account)]))?.first,
              let body = row.blob("body"), let sig = row.blob("sig") else { return nil }
        return try? DeviceListRules.check(account: account, body: body, sig: sig).get()
    }

    /// Wirksame Geräte von [account] (ohne gesperrte und fremde).
    func listedDevices(_ account: String) -> [ListedDevice] {
        ((try? db.query("SELECT key, kind, flags, added_at FROM listed_devices WHERE account = ? ORDER BY key", [.text(account)])) ?? []).compactMap { r in
            r.text("key").map { ListedDevice(key: $0, kind: Int(r.int("kind")), flags: Int(r.int("flags")), addedAt: r.int("added_at")) }
        }
    }

    /// Alle Konten mit geprüfter Liste und ihre wirksamen Geräte.
    func allListedDevices() -> [String: [ListedDevice]] {
        var out: [String: [ListedDevice]] = [:]
        for r in (try? db.query("SELECT key, account, kind, flags, added_at FROM listed_devices ORDER BY account, key")) ?? [] {
            guard let key = r.text("key"), let account = r.text("account") else { continue }
            out[account, default: []].append(ListedDevice(key: key, kind: Int(r.int("kind")), flags: Int(r.int("flags")), addedAt: r.int("added_at")))
        }
        return out
    }

    func revokedDevices(_ account: String) -> Set<String> {
        Set(((try? db.query("SELECT key FROM revoked_devices WHERE account = ?", [.text(account)])) ?? []).compactMap { $0.text("key") })
    }

    /// Welchem Konto ein Schlüssel schon gehört: als Gerät oder Widerruf einer Liste, oder weil er selbst ein Konto mit Liste ist.
    func deviceOwner(_ key: String) -> String? {
        for sql in ["SELECT account FROM listed_devices WHERE key = ?", "SELECT account FROM revoked_devices WHERE key = ?", "SELECT account FROM device_lists WHERE account = ?"] {
            if let a = (try? db.query(sql, [.text(key)]))?.first?.text("account") { return a }
        }
        return nil
    }

    /// Übernimmt eine Liste nach DeviceListRules.decide.
    func applyDeviceList(_ list: VerifiedDeviceList, devices: [ListedDevice], newlyRevoked: Set<String>) {
        let now = Store.now()
        _ = try? db.transaction {
            try db.execute("INSERT OR REPLACE INTO device_lists(account, version, body, sig, at) VALUES(?, ?, ?, ?, ?)",
                           [.text(list.account), .int(list.version), .blob(list.body), .blob(list.sig), .int(now)])
            try db.execute("DELETE FROM listed_devices WHERE account = ?", [.text(list.account)])
            for d in devices {
                try db.execute("INSERT OR REPLACE INTO listed_devices(key, account, kind, flags, added_at) VALUES(?, ?, ?, ?, ?)",
                               [.text(d.key), .text(list.account), .int(Int64(d.kind)), .int(Int64(d.flags)), .int(d.addedAt)])
            }
            for key in newlyRevoked {
                try db.execute("INSERT OR IGNORE INTO revoked_devices(key, account, at) VALUES(?, ?, ?)", [.text(key), .text(list.account), .int(now)])
            }
        }
    }
}
