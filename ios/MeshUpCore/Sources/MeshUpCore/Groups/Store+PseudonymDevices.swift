import Foundation

/// Zustellschlüssel eines Pseudonyms auf einem eigenen Gerät (PseudonymDeviceEntity der App). Beim Gerät selbst steht der private
/// Schlüssel versiegelt darin ([sealed], PseudonymSeal); bei den anderen nil.
struct PseudonymDeviceRow: Sendable, Equatable {
    var pseudonym: String
    var delivery: String
    var device: String
    var sealed: Data?
    var addedAt: Int64
}

/// Ein wartender Eintrag des Weiterreichens (PseudonymFanout.Queued der App).
struct PseudonymFanoutRow: Sendable, Equatable {
    var id: Int64
    var pseudonym: String
    var item: PseudonymItem
}

extension Store {
    // ---------------------------------------------------------------- Zustellschlüssel

    func pseudonymDevices(_ pseudonym: String) -> [PseudonymDeviceRow] {
        ((try? db.query("SELECT * FROM pseudonym_devices WHERE pseudonym = ? ORDER BY added_at", [.text(pseudonym)])) ?? []).map(Store.pseudonymDeviceRow)
    }

    /// Eigene Zustellschlüssel (mit versiegeltem privatem Schlüssel) aller Pseudonyme.
    func ownPseudonymDeliveries() -> [PseudonymDeviceRow] {
        ((try? db.query("SELECT * FROM pseudonym_devices WHERE sealed IS NOT NULL")) ?? []).map(Store.pseudonymDeviceRow)
    }

    /// Pseudonym zum eigenen Zustellschlüssel [delivery] (Identities.pseudonymOfDelivery); nil = keiner.
    func pseudonymOfDelivery(_ delivery: String) -> String? {
        (try? db.query("SELECT pseudonym FROM pseudonym_devices WHERE delivery_key = ? AND sealed IS NOT NULL", [.text(delivery)]))?.first?.text("pseudonym")
    }

    func upsertPseudonymDevice(_ r: PseudonymDeviceRow) {
        try? db.execute("INSERT OR REPLACE INTO pseudonym_devices(pseudonym, delivery_key, device_key, sealed, added_at) VALUES(?, ?, ?, ?, ?)",
                        [.text(r.pseudonym), .text(r.delivery), .text(r.device), r.sealed.map { .blob($0) } ?? .null, .int(r.addedAt)])
    }

    func deletePseudonymDevice(_ pseudonym: String, delivery: String) {
        try? db.execute("DELETE FROM pseudonym_devices WHERE pseudonym = ? AND delivery_key = ?", [.text(pseudonym), .text(delivery)])
    }

    private static func pseudonymDeviceRow(_ r: SQLiteDatabase.Row) -> PseudonymDeviceRow {
        PseudonymDeviceRow(pseudonym: r.text("pseudonym") ?? "", delivery: r.text("delivery_key") ?? "", device: r.text("device_key") ?? "",
                           sealed: r.blob("sealed"), addedAt: r.int("added_at"))
    }

    // ---------------------------------------------------------------- Weiterreichen

    func enqueuePseudonymFanout(_ pseudonym: String, _ item: PseudonymItem) {
        try? db.execute("INSERT INTO pseudonym_fanout(pseudonym, chat, inner, from_key) VALUES(?, ?, ?, ?)",
                        [.text(pseudonym), .text(item.chat), .blob(item.inner), .optionalText(item.from)])
    }

    func pseudonymFanoutQueue() -> [PseudonymFanoutRow] {
        ((try? db.query("SELECT * FROM pseudonym_fanout ORDER BY id")) ?? []).map { r in
            PseudonymFanoutRow(id: r.int("id"), pseudonym: r.text("pseudonym") ?? "",
                               item: PseudonymItem(chat: r.text("chat") ?? "", inner: r.blob("inner") ?? Data(), from: r.text("from_key")))
        }
    }

    func deletePseudonymFanout(_ ids: [Int64]) {
        guard !ids.isEmpty else { return }
        _ = try? db.transaction {
            for id in ids { try db.execute("DELETE FROM pseudonym_fanout WHERE id = ?", [.int(id)]) }
        }
    }

    // ---------------------------------------------------------------- Engine

    /// Eigene Umschläge, die für Gerät [device] bereitliegen, aber an einen anderen Schlüssel als seinen gehen: der
    /// Pseudonym-Abgleich an den Zustellschlüssel dieses Geräts (MeshEngine.onLinkUp schickt sie wie die an das Gerät selbst).
    func deviceEnvelopeIds(device: String, tag: String, now: Int64) -> [String] {
        ((try? db.query("SELECT id FROM envelopes WHERE recipient = ? AND tag != ? AND expires_at > ? ORDER BY stored_at",
                        [.text(device), .text(tag), .int(now)])) ?? []).compactMap { $0.text("id") }
    }
}
