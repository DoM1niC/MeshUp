import Foundation

/// „Ben hat abgelehnt“ (Notifier.notifyLocationDeclined der App): Das Gegenüber teilt seinen Live-Standort nicht. Leise – kein Ton, kein
/// Banner – und weg beim Öffnen des Chats. Kommt wie eine Reaktion als MessengerEvent.incoming mit der kodierten Form als messageId.
public struct LocationDeclinedNotice: Sendable, Equatable {
    public var chat: String
    /// Meine Bitte.
    public var requestId: String

    public init(chat: String, requestId: String) {
        self.chat = chat
        self.requestId = requestId
    }

    static let prefix = "locdeclined:"

    public var eventId: String { Self.prefix + requestId }

    public init?(chat: String, eventId: String) {
        guard eventId.hasPrefix(Self.prefix), eventId.count > Self.prefix.count else { return nil }
        self.init(chat: chat, requestId: String(eventId.dropFirst(Self.prefix.count)))
    }

    /// Je Chat eine – die nächste ersetzt die vorige.
    public var notificationId: String { "location-declined-\(chat)" }

    public var userInfo: [String: String] { [NotificationKeys.chatKey: chat, NotificationKeys.locationDeclinedKey: requestId] }
}

extension Messenger {
    /// Stumm, gesperrt, blockiert, im offenen Chat bzw. nachgeliefert: nichts.
    func locationDeclined(_ chat: String, requestId: String) {
        guard !DeviceBridge.quiet, !(openChat == chat && foreground), !isBlocked(chat), !store.chatSettings(chat).muted, !store.lockedChats().contains(chat) else { return }
        emit(.incoming(chat: chat, messageId: LocationDeclinedNotice(chat: chat, requestId: requestId).eventId,
                       sender: String(localized: "\(displayName(chat)) hat abgelehnt"), preview: String(localized: "📍 Deine Bitte um den Live-Standort")))
    }
}
