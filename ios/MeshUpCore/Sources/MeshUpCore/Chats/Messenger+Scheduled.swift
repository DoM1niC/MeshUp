import Foundation

/// Geplante Nachrichten bearbeiten und sofort senden (wie in der App: über dem Eingabefeld „bearbeiten, löschen, sofort senden“).
extension Messenger {
    /// Text und Zeitpunkt einer geplanten Nachricht ändern.
    public func updateScheduled(_ id: String, text: String, at: Int64) {
        guard var s = store.scheduled().first(where: { $0.id == id }) else { return }
        // Erwähnungen wandern mit dem geänderten Text (was darin geändert wurde, wird gewöhnlicher Text).
        if !s.mentions.isEmpty { s.mentions = Mention.clean(MentionEditing.edit(old: s.text, new: text, mentions: s.mentions, expand: false).mentions, text: text) }
        s.text = text
        s.sendAt = at
        s.held = false
        store.schedule(s)
        emit(.changed(chat: s.chat))
    }

    /// Geplante Nachricht jetzt gleich senden.
    @discardableResult
    public func sendScheduledNow(_ id: String) async -> String? {
        guard let s = store.scheduled().first(where: { $0.id == id }) else { return nil }
        // Text samt Antwort und Erwähnungen bzw. Medien (Chats/Messenger+ScheduledMedia.swift).
        return await sendScheduled(s, automatic: false)
    }
}
