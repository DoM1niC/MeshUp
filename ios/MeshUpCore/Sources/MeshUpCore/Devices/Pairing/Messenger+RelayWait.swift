import Foundation

/// Zweitgerät: „Wartet auf dein Hauptgerät“ (own_relays mit origin = null, OwnSync.onEnvelopeDelivered und
/// MessageInfo.waitingForPrimary der App). Was an ältere Gegenüber über das Hauptgerät geht (sealRelay), wartet, bis das
/// Hauptgerät den Umschlag abgeholt hat – dann gilt es als übergeben (✓); zugestellt meldet das Hauptgerät später
/// (own-receipt). Läuft der Umschlag ab, wartet nichts mehr.
extension Store {
    func noteRelayWaits(envelope: String, recipients: [String], chat: String, messageId: String, expiresAt: Int64, now: Int64) {
        try? db.execute("DELETE FROM own_relay_waits WHERE expires_at <= ?", [.int(now)])
        for r in recipients {
            try? db.execute("INSERT OR IGNORE INTO own_relay_waits(envelope_id, recipient, chat, message_id, expires_at) VALUES(?, ?, ?, ?, ?)",
                            [.text(envelope), .text(r), .text(chat), .text(messageId), .int(expiresAt)])
        }
    }

    /// Umschlag [envelope] ist beim Hauptgerät: (Empfänger, Chat, Nachricht) – danach wartet nichts mehr darauf.
    func takeRelayWaits(_ envelope: String) -> [(recipient: String, chat: String, messageId: String)] {
        let rows = (try? db.query("SELECT recipient, chat, message_id FROM own_relay_waits WHERE envelope_id = ?", [.text(envelope)])) ?? []
        guard !rows.isEmpty else { return [] }
        try? db.execute("DELETE FROM own_relay_waits WHERE envelope_id = ?", [.text(envelope)])
        return rows.compactMap { r in
            guard let recipient = r.text("recipient"), let chat = r.text("chat"), let id = r.text("message_id") else { return nil }
            return (recipient, chat, id)
        }
    }

    /// Empfänger der Nachricht [messageId] in [chat], die noch auf das Hauptgerät warten.
    func relayWaits(chat: String, messageId: String, now: Int64) -> Set<String> {
        let rows = (try? db.query("SELECT DISTINCT recipient FROM own_relay_waits WHERE chat = ? AND message_id = ? AND expires_at > ?",
                                  [.text(chat), .text(messageId), .int(now)])) ?? []
        return Set(rows.compactMap { $0.text("recipient") })
    }
}

extension Messenger {
    /// Aus sealRelay: Umschlag [envelope] ans Hauptgerät trägt Inhalt mit Kennung [tag] für [recipients].
    func noteRelayWait(envelope: String, recipients: [String], tag: String?, ttlMs: Int64) {
        guard !isPrimary, let tag, tag != receiptTag, !tag.hasPrefix("story:") else { return }
        let target: (chat: String, id: String)
        if let (chat, id) = Messenger.groupEnvelopeTag(tag) {
            target = (chat, id)
        } else if let only = recipients.first, recipients.count == 1, store.message(tag, chat: only)?.outgoing == true {
            target = (only, tag)
        } else {
            return
        }
        let now = Store.now()
        store.noteRelayWaits(envelope: envelope, recipients: recipients, chat: target.chat, messageId: target.id, expiresAt: now + ttlMs, now: now)
    }

    /// DONE eines eigenen Umschlags: hat das Hauptgerät einen weiterzureichenden abgeholt, ist die Nachricht an diese
    /// Empfänger übergeben (✓) und wartet nicht mehr.
    func relayWaitsPickedUp(_ envelopeId: String) {
        let rows = store.takeRelayWaits(envelopeId)
        guard !rows.isEmpty else { return }
        let now = Store.now()
        for r in rows {
            store.updateReceipt(chat: r.chat, messageId: r.messageId, peer: r.recipient) { if $0.sentAt == 0 { $0.sentAt = now } }
            if r.chat == r.recipient {
                store.raiseStatus(chat: r.chat, ids: [r.messageId], to: .sent)
            } else if store.raiseGroupReceipt(chat: r.chat, messageId: r.messageId, member: r.recipient, to: .sent) {
                refreshGroupStatus(chat: r.chat, messageId: r.messageId)
            }
        }
        for chat in Set(rows.map(\.chat)) { emit(.changed(chat: chat)) }
    }

    /// Empfänger von [m], für die das Hauptgerät den Umschlag noch nicht abgeholt hat (nur auf einem Zweitgerät).
    func waitingForPrimary(_ m: ChatMessage) -> Set<String> {
        guard !isPrimary, m.outgoing else { return [] }
        return store.relayWaits(chat: m.chat, messageId: m.id, now: Store.now())
    }
}
