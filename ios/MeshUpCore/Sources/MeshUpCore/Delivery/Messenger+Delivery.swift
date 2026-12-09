import Foundation

extension Store {
    /// Eigene Umschläge von Chat-Nachrichten, die noch nicht zugestellt sind – je Nachricht und Empfänger (observePendingMessages
    /// der App). Einzelchats tragen die Nachrichten-ID, Gruppen „Gruppe/Nachricht“ (Messenger.groupEnvelopeTag); beides über den
    /// Primärschlüssel der Nachrichten. [chat]/[messageId]: nur diese Nachricht.
    func pendingEnvelopes(chat: String? = nil, messageId: String? = nil) -> [PendingEnvelope] {
        var filter = ""
        var args = [SQLiteDatabase.Value]()
        if let chat, let messageId {
            filter = " AND m.chat = ? AND m.id = ?"
            args = [.text(chat), .text(messageId)]
        }
        let columns = "m.chat AS chat, m.id AS mid, e.recipient AS recipient, e.created_at AS created_at, e.expires_at AS expires_at, e.transmitted AS transmitted, e.mailbox AS mailbox"
        let sql = """
            SELECT \(columns) FROM envelopes e JOIN messages m ON m.chat = e.recipient AND m.id = e.message_id
              WHERE m.outgoing = 1 AND m.deleted = 0\(filter)
            UNION ALL
            SELECT \(columns) FROM envelopes e JOIN messages m
              ON m.chat = substr(e.message_id, 1, instr(e.message_id, '/') - 1) AND m.id = substr(e.message_id, instr(e.message_id, '/') + 1)
              WHERE instr(e.message_id, '/') > 0 AND m.outgoing = 1 AND m.deleted = 0\(filter)
            """
        return ((try? db.query(sql, args + args)) ?? []).compactMap { r in
            guard let chat = r.text("chat"), let id = r.text("mid"), let recipient = r.text("recipient") else { return nil }
            let mailbox = Int(r.int("mailbox"))
            return PendingEnvelope(chat: chat, messageId: id, recipient: recipient, createdAt: r.int("created_at"), expiresAt: r.int("expires_at"),
                                   transmitted: r.int("transmitted") != 0,
                                   deposited: mailbox == MailboxState.deposited || mailbox == MailboxState.depositedSelfWake)
        }
    }

    /// Alle eigenen Umschläge (auch Lesebestätigungen, Profil, Status …).
    func envelopeCount() -> Int {
        Int((try? db.query("SELECT COUNT(*) AS n FROM envelopes"))?.first?.int("n") ?? 0)
    }
}

extension Messenger {
    /// Eigene Chat-Nachrichten, die noch nicht überall angekommen sind – je Nachricht und Empfänger.
    public func pendingDeliveries() -> [PendingEnvelope] { store.pendingEnvelopes() }

    /// Dasselbe für eine Nachricht (in Gruppen je Mitglied, das sie noch nicht hat).
    public func pendingDeliveries(chat: String, messageId: String) -> [PendingEnvelope] {
        store.pendingEnvelopes(chat: chat, messageId: messageId)
    }

    /// Weitere eigene Umschläge ohne Chat-Nachricht (Lesebestätigungen, Profil, Status …; otherCount der App).
    public func otherPendingCount() -> Int { max(0, store.envelopeCount() - store.pendingEnvelopes().count) }

    /// Lage jetzt (PendingDeliveries.linkState der App).
    public func deliveryLinks() async -> DeliveryLinks {
        let wakeable = Set(store.contacts().filter { !$0.mailboxes.isEmpty }.map(\.key))
        return DeliveryLinks(own: OwnLink(internet: internetAvailable(), nodes: await relay.nodeState()),
                             connected: await connectedAccounts(), wakeable: wakeable, at: Store.now())
    }
}
