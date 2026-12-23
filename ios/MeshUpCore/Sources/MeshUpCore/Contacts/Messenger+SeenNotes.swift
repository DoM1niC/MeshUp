import Foundation

/// Umschlag-Kennung der „zuletzt online“-Hinweise (Outbox.SEEN_TAG der App): kein Weckruf, kein Tunnel ihretwegen, je Empfänger nur der
/// neueste – hier wie im Postfach (Platz „seen“, nur an Nodes, die Plätze kennen).
let seenTag = "seen"

/// „Zuletzt online“ über das Postfach (data/SeenNotes.kt der App): Direkt geht der eigene Stand nur über eine Verbindung. Zwei schlafende
/// Handys verbinden sich aber erst, wenn eine Nachricht wartet – bis dahin sähen Kontakte einen alten Stand. Darum legt die App beim
/// Schließen einen kleinen Hinweis in die Postfächer der Kontakte, die ihn sehen dürfen; sie holen ihn beim nächsten Öffnen ab. Wer
/// ihn nicht mehr sehen darf, bekommt einmal „nicht mehr sichtbar“ (0), das den alten ersetzt.
enum SeenNoteRules {
    private static let day: Int64 = 24 * 3_600_000
    /// Nicht gespeicherte Gegenüber zählen, solange ihr Chat in dieser Zeit aktiv war (gespeicherte Kontakte immer).
    static let recentMs = 30 * day
    static let maxContacts = 50
    /// Frühestens so bald wieder eine Runde (Öffnen und Schließen kurz hintereinander).
    static let minGapMs: Int64 = 2 * 60_000
    /// So lange liegt ein Hinweis höchstens im Postfach – so lange gilt er als geschickt.
    static let keepMs = 7 * day

    /// [visible] bekommen den eigenen Stand, [hidden] „nicht mehr sichtbar“; [notified] = wem wann zuletzt einer ging (danach zu merken).
    struct Plan: Equatable {
        var visible: [String]
        var hidden: [String]
        var notified: [String: Int64]
    }

    /// [recent]: jüngste zuerst. Ohne [round] (zu kurz nach der letzten) gehen nur die „nicht mehr sichtbar“ hinaus.
    static func plan(recent: [String], allowed: Set<String>, notified: [String: Int64], now: Int64, round: Bool) -> Plan {
        var kept = notified.filter { (0..<keepMs).contains(now - $0.value) }
        let hidden = kept.keys.filter { !allowed.contains($0) }.sorted()
        var seen = Set<String>()
        let visible = round ? Array(recent.filter { allowed.contains($0) && seen.insert($0).inserted }.prefix(maxContacts)) : []
        for k in hidden { kept[k] = nil }
        for k in visible { kept[k] = now }
        return Plan(visible: visible, hidden: hidden, notified: kept)
    }

    /// Ist eine neue Runde dran? Auch nach einer zurückgestellten Uhr.
    static func round(last: Int64, now: Int64) -> Bool { last <= 0 || now < last || now - last >= minGapMs }
}

extension Messenger {
    private static let seenNotified = "seen.notified", seenRound = "seen.round"

    /// Die App ist eben in den Hintergrund gegangen – vor dem Ablegen im Postfach ([willSleep]).
    func leaveSeenNotes(now: Int64 = Store.now()) async {
        let at = lastActive
        guard at > 0, !profileName.isEmpty, await mailbox.isEnabled, await !engine.holding else { return }
        let notified = store.setting(Messenger.seenNotified).flatMap { try? JSONDecoder().decode([String: Int64].self, from: Data($0.utf8)) } ?? [:]
        let round = SeenNoteRules.round(last: Int64(store.setting(Messenger.seenRound) ?? "") ?? 0, now: now)
        let recent = round ? seenNoteTargets(now: now) : []
        let shared = privacy.lastSeen
        let allowed = Set(recent + notified.keys).filter { ProfileRules.visible(to: store.contact($0), shared) }
        let plan = SeenNoteRules.plan(recent: recent, allowed: allowed, notified: notified, now: now, round: round)
        // Über das Hauptgerät ginge „nicht mehr sichtbar“ als dessen Stand – dann eben keiner.
        let ids = plan.visible.compactMap { seenNote($0, at: at) } + plan.hidden.filter { !needsRelay($0) }.compactMap { seenNote($0, at: 0) }
        if let data = try? JSONEncoder().encode(plan.notified) { store.setSetting(Messenger.seenNotified, String(decoding: data, as: UTF8.self)) }
        if round { store.setSetting(Messenger.seenRound, String(now)) }
        if !ids.isEmpty { await engine.announce(ids) }
    }

    /// Gespeicherte Kontakte und Gegenüber der letzten Einzelchats mit Postfach, wer zuletzt schrieb zuerst – ohne Bridges, eigene Geräte
    /// und solche, die nur übers Hauptgerät gehen.
    private func seenNoteTargets(now: Int64) -> [String] {
        let bridges = Set(store.netBridges().map(\.key))
        return store.chatSummaries(now: now)
            .filter { c in
                let k = c.contact.key
                return (c.contact.saved || (c.last?.receivedAt ?? 0) >= now - SeenNoteRules.recentMs) && !c.contact.blocked && k.isMeshKey && k != myKey
                    && !bridges.contains(k) && !isOwnDevice(k) && !needsRelay(k)
                    && (!c.contact.mailboxes.isEmpty || deliveryTargets(k).keys.contains { !(store.deviceMailboxes($0) ?? []).isEmpty })
            }
            .sorted { ($0.last?.receivedAt ?? 0) > ($1.last?.receivedAt ?? 0) }
            .map(\.contact.key)
    }

    /// Neuer Hinweis an [key] – der bisherige, noch nicht zugestellte fällt weg.
    private func seenNote(_ key: String, at: Int64) -> String? {
        for device in Set(deliveryTargets(key).keys).union([key]) { store.deleteOwnEnvelopes(messageTag: seenTag, recipient: device) }
        return try? seal(.lastSeen(at: at), to: key, messageId: seenTag, ttlMs: SeenNoteRules.keepMs)
    }
}

extension Store {
    /// Umschläge, für die es sich lohnt, eine Verbindung aufzubauen: ohne Status, Feed-Beiträge und „zuletzt online“ (PENDING_DEVICES
    /// der App) – die gehen mit, wenn eine steht, sonst über das Postfach.
    static let urgent = "(message_id IS NULL OR (message_id NOT LIKE 'story:%' AND message_id NOT LIKE 'feed:%' AND message_id <> '\(seenTag)'))"

    /// Empfänger, zu denen eine Verbindung gesucht wird.
    func wantedRecipients(now: Int64) -> Set<String> {
        Set(((try? db.query("SELECT DISTINCT recipient FROM envelopes WHERE expires_at > ? AND \(Store.urgent)", [.int(now)])) ?? []).compactMap { $0.text("recipient") })
    }

    /// Empfänger mit wartenden „zuletzt online“-Hinweisen.
    func seenNoteRecipients(now: Int64) -> Set<String> {
        Set(((try? db.query("SELECT DISTINCT recipient FROM envelopes WHERE expires_at > ? AND message_id = ?", [.int(now), .text(seenTag)])) ?? [])
            .compactMap { $0.text("recipient") })
    }

    func deleteOwnEnvelopes(messageTag: String, recipient: String) {
        try? db.execute("DELETE FROM envelopes WHERE message_id = ? AND recipient = ?", [.text(messageTag), .text(recipient)])
    }
}
