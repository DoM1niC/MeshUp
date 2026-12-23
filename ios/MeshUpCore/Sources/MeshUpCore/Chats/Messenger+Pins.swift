import Foundation

/// Regeln für angepinnte Nachrichten (data/Pins.kt der App, wie bei WhatsApp): für alle im Chat, für 24 Stunden, 7 oder 30 Tage,
/// höchstens drei zugleich – eine neue löst die älteste ab; verspätete ältere Änderungen überholen neuere nicht.
public enum PinRules {
    /// Höchstens so viele laufende Pins je Chat.
    public static let max = 3
    static let hourMs: Int64 = 3_600_000
    static let dayMs: Int64 = 24 * hourMs
    /// Wählbare Dauern: 24 Stunden, 7 Tage, 30 Tage.
    public static let durations: [Int64] = [dayMs, 7 * dayMs, 30 * dayMs]
    /// Vorauswahl.
    public static let defaultDuration: Int64 = 7 * dayMs
    /// Längste Dauer, die ein Empfänger annimmt (30 Tage und etwas Spielraum).
    public static let maxDurationMs: Int64 = 30 * dayMs + hourMs

    /// Was sich anpinnen lässt: was jemand geschrieben oder geschickt hat – keine Hinweise, keine Anrufe, nichts Gelöschtes und
    /// keine „Einmal ansehen“-Medien.
    public static func canPin(_ m: ChatMessage) -> Bool { !m.deleted && m.kind != .system && m.media?.viewOnce == nil }

    /// Darf jemand anpinnen bzw. lösen? Im Einzelchat beide; in Gruppen die Mitglieder – ist die Gruppe auf Admins beschränkt, nur
    /// die Admins.
    public static func mayPin(group: Bool, member: Bool, admin: Bool, adminsOnly: Bool) -> Bool { !group || (member && (admin || !adminsOnly)) }

    /// Ende eines empfangenen Pins nach der eigenen Uhr (Dauer ab Empfang): 0 = gelöst, nil = ungültige Dauer.
    public static func untilFor(_ durationMs: Int64, now: Int64) -> Int64? {
        if durationMs == 0 { return 0 }
        guard durationMs > 0, durationMs <= maxDurationMs else { return nil }
        return now + durationMs
    }

    /// Eine Änderung gilt nur, wenn sie neuer ist als die gespeicherte ([changedAt] nil = noch keine).
    public static func isNewer(_ changedAt: Int64?, at: Int64) -> Bool { changedAt.map { at > $0 } ?? true }

    /// Laufende Pins ([active], neueste zuerst), die ein neuer Pin für [messageId] ablöst: danach höchstens [max].
    public static func displaced(_ active: [String], messageId: String) -> [String] {
        Array(active.filter { $0 != messageId }.dropFirst(max - 1))
    }
}

/// Eine angepinnte Nachricht für die Leiste oben im Chat.
public struct PinnedMessage: Sendable, Equatable, Identifiable {
    public var message: ChatMessage
    public var pinnedAt: Int64
    public var until: Int64
    public var id: String { message.id }
}

extension Messenger {
    /// Pin anwenden – eigener, empfangener oder vom eigenen Gerät: Dauer geprüft, ältere Änderungen überholen nicht, eine vierte
    /// löst die älteste ab. Beim Anpinnen steht ein Hinweis im Verlauf ([by] = wer, nil = man selbst). false = nicht übernommen.
    @discardableResult
    func applyPin(chat: String, id: String, durationMs: Int64, at: Int64, by: String? = nil) -> Bool {
        let now = Store.now()
        guard let until = PinRules.untilFor(durationMs, now: now) else { return false }
        let entry = store.pinEntry(chat: chat, id: id)
        guard PinRules.isNewer(entry?.changedAt, at: at) else { return false }
        if until > 0 {
            if let m = store.message(id, chat: chat), !PinRules.canPin(m) { return false }
            for old in PinRules.displaced(pins(chat: chat).map(\.message.id), messageId: id) {
                store.setPinned(chat: chat, id: old, until: 0)
                store.setPinEntry(chat: chat, id: old, pinnedAt: store.pinEntry(chat: chat, id: old)?.pinnedAt ?? 0, changedAt: at)
            }
            let running = (store.message(id, chat: chat)?.pinnedUntil ?? 0) > now
            store.setPinEntry(chat: chat, id: id, pinnedAt: running ? entry?.pinnedAt ?? now : now, changedAt: at)
        } else {
            store.setPinEntry(chat: chat, id: id, pinnedAt: entry?.pinnedAt ?? 0, changedAt: at)
        }
        store.setPinned(chat: chat, id: id, until: until)
        if until > 0 { addGroupNote(chat, by.map { GroupNote(.pinned, by: $0) } ?? GroupNote(.pinnedYou), refersTo: id) }
        return true
    }

    /// Laufende Pins des Chats, neueste zuerst (wie die App: nach dem Anpinnen; gleichzeitig angekommene nach der Zeit der
    /// Änderung beim Absender). Ältere ohne Zeitpunkt nach ihrem Ende.
    public func pins(chat: String) -> [PinnedMessage] {
        let now = Store.now()
        return store.pinnedMessages(chat: chat, now: now).map { m in
            let entry = store.pinEntry(chat: chat, id: m.id)
            return (PinnedMessage(message: m, pinnedAt: entry?.pinnedAt ?? 0, until: m.pinnedUntil), entry?.changedAt ?? 0)
        }.sorted { ($0.0.pinnedAt, $0.1, $0.0.until) > ($1.0.pinnedAt, $1.1, $1.0.until) }.map(\.0)
    }
}

extension Store {
    /// Tabellen der Chat-Ansicht (angepinnt seit, Eigene Emojis der Netze): benannte Schritte, je einmal ausgeführt.
    static let chatViewMigrations: [(name: String, statements: [String])] = [
        ("chatview.1-pins", [
            // Wann angepinnt (Reihenfolge, Ablösen der ältesten) und wann zuletzt geändert (ältere überholen nicht) – das Ende
            // steht wie bisher in messages.pinned_until.
            "CREATE TABLE IF NOT EXISTS cv_pins(chat TEXT NOT NULL, id TEXT NOT NULL, pinned_at INTEGER NOT NULL DEFAULT 0, changed_at INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(chat, id))",
        ]),
    ] + customEmojiMigrations

    func pinEntry(chat: String, id: String) -> (pinnedAt: Int64, changedAt: Int64)? {
        guard let r = (try? db.query("SELECT pinned_at, changed_at FROM cv_pins WHERE chat = ? AND id = ?", [.text(chat), .text(id)]))?.first else { return nil }
        return (r.int("pinned_at"), r.int("changed_at"))
    }

    func setPinEntry(chat: String, id: String, pinnedAt: Int64, changedAt: Int64) {
        try? db.execute("INSERT OR REPLACE INTO cv_pins(chat, id, pinned_at, changed_at) VALUES(?, ?, ?, ?)",
                        [.text(chat), .text(id), .int(pinnedAt), .int(changedAt)])
    }

    /// Laufend angepinnte, nicht gelöschte Nachrichten eines Chats.
    func pinnedMessages(chat: String, now: Int64) -> [ChatMessage] {
        let rows = (try? db.query("SELECT id FROM messages WHERE chat = ? AND pinned_until > ? AND deleted = 0 AND (expires_at = 0 OR expires_at > ?)",
                                  [.text(chat), .int(now), .int(now)])) ?? []
        return rows.compactMap { $0.text("id") }.compactMap { message($0, chat: chat) }
    }
}
