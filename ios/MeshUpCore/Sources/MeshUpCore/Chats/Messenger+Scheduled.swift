import Foundation

/// Geplante Nachrichten bearbeiten und sofort senden (wie in der App: über dem Eingabefeld „bearbeiten, löschen, sofort senden“).
extension Messenger {
    /// Text und Zeitpunkt einer geplanten Nachricht ändern.
    public func updateScheduled(_ id: String, text: String, at: Int64) {
        guard var s = store.scheduled().first(where: { $0.id == id }) else { return }
        s.text = text
        s.sendAt = at
        store.schedule(s)
        emit(.changed(chat: s.chat))
    }

    /// Geplante Nachricht jetzt gleich senden.
    @discardableResult
    public func sendScheduledNow(_ id: String) async -> String? {
        guard let s = store.scheduled().first(where: { $0.id == id }) else { return nil }
        store.unschedule(id)
        emit(.changed(chat: s.chat))
        return try? await send(OutgoingMessage(text: s.text), to: s.chat)
    }
}
