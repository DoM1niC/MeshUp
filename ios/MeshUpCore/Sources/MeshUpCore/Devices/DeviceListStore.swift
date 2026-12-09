import Foundation

extension Store {
    /// Zuletzt übernommene Liste von [account] – erneut geprüft, wie gespeichert. Auch die eigene steht hier.
    func deviceList(_ account: String) -> VerifiedDeviceList? {
        guard let row = (try? db.query("SELECT body, sig FROM device_lists WHERE account = ?", [.text(account)]))?.first,
              let body = row.blob("body"), let sig = row.blob("sig") else { return nil }
        return try? DeviceListRules.check(account: account, body: body, sig: sig).get()
    }

    /// Version der gespeicherten Liste von [account] (0 = keine), ohne sie neu zu prüfen.
    func deviceListVersion(_ account: String) -> Int64 {
        (try? db.query("SELECT version FROM device_lists WHERE account = ?", [.text(account)]))?.first?.int("version") ?? 0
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

    /// Alle je gesperrten Schlüssel von [account] (genannte Widerrufe und entfernte Geräte).
    func revokedDevices(_ account: String) -> Set<String> {
        Set(((try? db.query("SELECT key FROM device_revocations WHERE account = ?", [.text(account)])) ?? []).compactMap { $0.text("key") })
    }

    /// Welchem Konto ein Schlüssel gehört: als Gerät seiner Liste, als einst gelistetes, jetzt gesperrtes Gerät (Daos.ownerOf der
    /// App zählt nur Widerrufe mit wasDevice) oder weil er selbst ein Konto mit Liste ist.
    func deviceOwner(_ key: String) -> String? {
        for sql in ["SELECT account FROM listed_devices WHERE key = ?", "SELECT account FROM device_revocations WHERE key = ? AND was_device = 1",
                    "SELECT account FROM device_lists WHERE account = ?"] {
            if let a = (try? db.query(sql, [.text(key)]))?.first?.text("account") { return a }
        }
        return nil
    }

    /// Konto zu einem Absender bzw. Empfänger: das Konto eines gelisteten Geräts, sonst der Schlüssel selbst (DeviceLists.accountOf).
    func accountOf(_ key: String) -> String {
        if let a = (try? db.query("SELECT account FROM listed_devices WHERE key = ?", [.text(key)]))?.first?.text("account") { return a }
        return key
    }

    /// Gesperrtes, früheres Gerät, das keine Liste mehr nennt (DeviceLists.isRevokedDevice): Inhalte von ihm verwerfen.
    func isRevokedDevice(_ key: String) -> Bool {
        guard (try? db.query("SELECT 1 FROM device_revocations WHERE key = ? AND was_device = 1", [.text(key)]))?.first != nil else { return false }
        return (try? db.query("SELECT 1 FROM listed_devices WHERE key = ?", [.text(key)]))?.first == nil
    }

    /// Übernimmt eine Liste nach DeviceListRules.decide. [wasDevice] = die neu gesperrten Schlüssel, die vorher Gerät des Kontos waren.
    func applyDeviceList(_ list: VerifiedDeviceList, devices: [ListedDevice], newlyRevoked: Set<String>, wasDevice: Set<String> = []) {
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
                try db.execute("INSERT OR IGNORE INTO device_revocations(account, key, at, was_device) VALUES(?, ?, ?, ?)",
                               [.text(list.account), .text(key), .int(now), .bool(wasDevice.contains(key))])
            }
        }
    }

    // ---------------------------------------------------------------- eigene Liste an Kontakte

    /// Version der eigenen Liste, die [account] bestätigt hat bzw. die unterwegs ist.
    func deviceListShare(_ account: String) -> (sent: Int64, envelope: String?, acked: Int64) {
        guard let r = (try? db.query("SELECT sent_version, envelope_id, acked_version FROM device_list_shares WHERE account = ?", [.text(account)]))?.first else {
            return (0, nil, 0)
        }
        return (r.int("sent_version"), r.text("envelope_id"), r.int("acked_version"))
    }

    func markDeviceListSent(_ account: String, version: Int64, envelope: String?) {
        let acked = deviceListShare(account).acked
        try? db.execute("INSERT OR REPLACE INTO device_list_shares(account, sent_version, envelope_id, acked_version) VALUES(?, ?, ?, ?)",
                        [.text(account), .int(version), .optionalText(envelope), .int(acked)])
    }

    /// Bestätigt: per DONE des Umschlags mit der Liste, oder direkt über eine Verbindung (Frame DEVICES).
    func markDeviceListAcked(_ account: String, version: Int64) {
        let s = deviceListShare(account)
        try? db.execute("INSERT OR REPLACE INTO device_list_shares(account, sent_version, envelope_id, acked_version) VALUES(?, ?, ?, ?)",
                        [.text(account), .int(max(s.sent, version)), .optionalText(s.envelope), .int(max(s.acked, version))])
    }

    /// DONE eines Umschlags: war es der mit der eigenen Liste, gilt die Version als bestätigt.
    func deviceListEnvelopeDelivered(_ envelopeId: String) {
        try? db.execute("UPDATE device_list_shares SET acked_version = MAX(acked_version, sent_version) WHERE envelope_id = ?", [.text(envelopeId)])
    }

    /// Nach einer neuen Push-Adresse bzw. Liste: alle Kontakte bekommen sie erneut (DeviceLists.resetAcks).
    func resetDeviceListShares() {
        try? db.execute("DELETE FROM device_list_shares")
    }

    // ---------------------------------------------------------------- Hinweise je Gerät

    struct DeviceHint: Sendable {
        var key: String
        var account: String
        var nodes: [String]
        var mailboxes: [MailboxHint]
        var push: String?
        var features: Int
    }

    func deviceHint(_ key: String) -> DeviceHint? {
        guard let r = (try? db.query("SELECT * FROM device_hints WHERE key = ?", [.text(key)]))?.first, let account = r.text("account") else { return nil }
        let nodes = (r.text("nodes") ?? "").split(separator: ",").map(String.init).filter { !$0.isEmpty }
        let boxes = r.blob("mailboxes").flatMap { try? JSONDecoder().decode([MailboxHint].self, from: $0) } ?? []
        return DeviceHint(key: key, account: account, nodes: nodes, mailboxes: boxes, push: r.text("push"), features: Int(r.int("features")))
    }

    func updateDeviceHint(_ key: String, account: String, _ change: (inout DeviceHint) -> Void) {
        var h = deviceHint(key) ?? DeviceHint(key: key, account: account, nodes: [], mailboxes: [], push: nil, features: 0)
        h.account = account
        change(&h)
        let boxes = try? JSONEncoder().encode(h.mailboxes)
        try? db.execute("INSERT OR REPLACE INTO device_hints(key, account, nodes, mailboxes, push, features, at) VALUES(?, ?, ?, ?, ?, ?, ?)",
                        [.text(key), .text(account), .text(h.nodes.joined(separator: ",")), boxes.map { .blob($0) } ?? .null,
                         .optionalText(h.push), .int(Int64(h.features)), .int(Store.now())])
    }

    /// Postfächer eines Geräts eines nicht blockierten Kontakts (bzw. eines eigenen Geräts); nil = kein solches Gerät.
    func deviceMailboxes(_ key: String) -> [MailboxHint]? {
        guard let owner = deviceOwner(key), !isRevokedDevice(key), contact(owner).map({ !$0.blocked }) ?? false || owner == setting("devices.account")
        else { return nil }
        return deviceHint(key)?.mailboxes ?? []
    }

    func dropDeviceMailbox(_ key: String, node: String) {
        guard let h = deviceHint(key) else { return }
        updateDeviceHint(key, account: h.account) { $0.mailboxes.removeAll { $0.node == node } }
    }
}
