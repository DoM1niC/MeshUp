import Foundation

/// Welche Knöpfe eine Nachricht in ihrer Benachrichtigung bekommt (Notifier.notifyMessage der App).
extension Store {
    /// Fremde Bitte um den Live-Standort, die noch offen ist (LocationRequests.canAnswer).
    public func hasOpenLocationRequest(chat: String, id: String, now: Int64 = Store.now()) -> Bool {
        guard let m = message(id, chat: chat), !m.outgoing, let request = m.media?.locationRequest else { return false }
        return request.answer == MessageMedia.LocationRequest.open && request.until > now
    }

    /// Kategorie der Benachrichtigung: [NotificationKeys.locationRequestCategory] bzw. [NotificationKeys.messageCategory].
    public func notificationCategory(chat: String, id: String) -> String {
        hasOpenLocationRequest(chat: chat, id: id) ? NotificationKeys.locationRequestCategory : NotificationKeys.messageCategory
    }
}
