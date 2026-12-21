import Foundation

/// Benachrichtigung zu einer Reaktion auf eine eigene Nachricht (Notifier.notifyReaction der App): „Laura – Hat mit ❤️ auf
/// „Bis gleich“ reagiert“, in Gruppen unter dem Namen der Gruppe „Laura: Hat mit ❤️ …“. Kommt als MessengerEvent.incoming mit
/// der kodierten Form als messageId, dem Titel als sender und dem Text als preview – App und Notification Service Extension
/// gehen denselben Weg wie bei Nachrichten. Je Chat eine (reactionId der App): Die nächste Reaktion ersetzt die vorige.
public struct ReactionNotice: Sendable, Equatable {
    public var chat: String
    /// Eigene Nachricht, auf die reagiert wurde.
    public var messageId: String
    /// Wer reagiert hat.
    public var reactor: String

    public init(chat: String, messageId: String, reactor: String) {
        self.chat = chat
        self.messageId = messageId
        self.reactor = reactor
    }

    static let prefix = "reaction:"
    private static let separator: Character = "\u{1F}"

    /// Kodiert als messageId des Ereignisses: „reaction:Nachricht␟Wer“.
    public var eventId: String { Self.prefix + messageId + String(Self.separator) + reactor }

    public init?(chat: String, eventId: String) {
        guard eventId.hasPrefix(Self.prefix) else { return nil }
        let parts = eventId.dropFirst(Self.prefix.count).split(separator: Self.separator, omittingEmptySubsequences: false)
        guard parts.count == 2, !parts[0].isEmpty, !parts[1].isEmpty else { return nil }
        self.init(chat: chat, messageId: String(parts[0]), reactor: String(parts[1]))
    }

    /// Kennung der Benachrichtigung (UNNotificationRequest.identifier).
    public var notificationId: String { NotificationKeys.reaction(chat: chat) }

    /// Für userInfo: woran die App sie wiederfindet ([ShownNotification]).
    public var userInfo: [String: String] {
        [NotificationKeys.chatKey: chat, NotificationKeys.reactionKey: messageId, NotificationKeys.reactorKey: reactor]
    }
}

/// „Benachrichtigungen bei Reaktionen“ für Einzel- und Gruppenchats (reactionNotificationsDirect/Group der App) – nur auf diesem
/// Gerät, Standard an.
public struct ReactionNotifySettings: Sendable, Equatable {
    public var direct = true
    public var groups = true

    public init(direct: Bool = true, groups: Bool = true) {
        self.direct = direct
        self.groups = groups
    }
}

extension Messenger {
    static let reactionNotifyKeys = ["notify.reactions.direct", "notify.reactions.groups"]

    public var reactionNotifySettings: ReactionNotifySettings {
        let on = Messenger.reactionNotifyKeys.map { store.setting($0) != "0" }
        return ReactionNotifySettings(direct: on[0], groups: on[1])
    }

    public func setReactionNotifySettings(_ s: ReactionNotifySettings) {
        for (key, on) in zip(Messenger.reactionNotifyKeys, [s.direct, s.groups]) { store.setSetting(key, on ? nil : "0") }
    }

    /// Reaktion speichern (Store.setReaction) und – auf eine eigene Nachricht, mit neuem Emoji – Bescheid sagen
    /// (IncomingHandler.onReaction bzw. Networks.onReaction der App). [quiet] = nachgeliefert, ohne Benachrichtigung. [net]: Chat
    /// in einem anderen Netz – Titel und, in Gruppen, der Name des Reagierenden (nil = Einzelchat). Zurückgenommen: Die
    /// Benachrichtigung dazu räumt das Nachsehen weg (NotificationRules: Reaktion nicht mehr da).
    func applyReaction(chat: String, messageId: String, from: String, emoji: String, at: Int64, quiet: Bool = false,
                       net: (title: String, who: String?)? = nil) -> Bool {
        let before = store.message(messageId, chat: chat)?.reactions[from]?.emoji
        guard store.setReaction(chat: chat, messageId: messageId, from: from, emoji: emoji, at: at) else { return false }
        if !quiet, let m = store.message(messageId, chat: chat), let now = m.reactions[from]?.emoji, now != before {
            reactionNotice(m, from: from, emoji: now, net: net)
        }
        return true
    }

    /// Wie Notifier.notifyReaction der App: nur eigene Nachrichten, nicht im offenen Chat, nicht stummgeschaltet, nicht in
    /// gesperrten Chats (sie verrieten Namen und Inhalt), nicht nachgeliefert, nur wenn für Einzel- bzw. Gruppenchats gewünscht.
    /// Ohne Inhalt in Benachrichtigungen (App-Sperre) zeigt die App sie gar nicht.
    private func reactionNotice(_ m: ChatMessage, from: String, emoji: String, net: (title: String, who: String?)?) {
        guard m.outgoing, !m.deleted, m.kind != .system, from != myKey, !DeviceBridge.quiet, !isBlocked(from) else { return }
        guard !(openChat == m.chat && foreground), !store.chatSettings(m.chat).muted, !store.lockedChats().contains(m.chat) else { return }
        let group = store.group(m.chat)
        let isGroup = net.map { $0.who != nil } ?? (group != nil)
        let wanted = reactionNotifySettings
        guard isGroup ? wanted.groups : wanted.direct else { return }
        let text = m.media?.preview(text: m.text, outgoing: true) ?? TextFormat.plain(m.text)
        let said = String(localized: "Hat mit \(emoji) auf „\(String(text.prefix(60)))“ reagiert")
        let notice = ReactionNotice(chat: m.chat, messageId: m.id, reactor: from)
        let title: String
        var who: String?
        if let net {
            title = net.title
            who = net.who
        } else if let group {
            title = group.name.isEmpty ? String(localized: "Gruppe") : group.name
            let member = store.groupMembers(m.chat).first { $0.key == from }
            who = member.map { $0.anonymous ? GroupNote.anonymous($0.name.nilIfEmpty) : displayName(from, fallback: $0.name) } ?? displayName(from)
        } else {
            title = displayName(from)
        }
        emit(.incoming(chat: m.chat, messageId: notice.eventId, sender: title, preview: who.map { "\(Messenger.plainLabel($0)): \(said)" } ?? said))
    }
}
