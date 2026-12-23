import Foundation
import MeshUpCore
import UserNotifications

/// Benachrichtigung zu einer Reaktion auf eine eigene Nachricht (Notifier.notifyReaction der App; wann, sagt MeshUpCore
/// ReactionNotice): Titel und Text fertig vom Kern, der Reagierende als Person der Mitteilung, Antippen öffnet den Chat. Je Chat
/// eine – die nächste ersetzt die vorige. Für die App und die Notification Service Extension (project.yml).
enum ReactionNotifications {
    /// nil = nicht zeigen: Benachrichtigungen aus bzw. App-Sperre ohne Inhalt (die Reaktion verriete schon zu viel).
    static func content(_ notice: ReactionNotice, title: String, body: String, prefs: NotificationPrefs) -> UNMutableNotificationContent? {
        guard prefs.enabled, !prefs.hideContent else { return nil }
        let content = UNMutableNotificationContent()
        content.title = title
        content.body = body
        content.sound = NotificationSounds.sound(.reactions)
        content.threadIdentifier = notice.chat
        content.categoryIdentifier = NotificationKeys.reactionCategory
        content.userInfo = notice.userInfo
        return content
    }

    /// Der Reagierende als Person, in Gruppen unter Name und Bild der Gruppe. Den Namen nimmt sie aus dem Text („Anna: …“),
    /// damit die Mitteilung ihn nicht doppelt zeigt.
    static func sender(_ notice: ReactionNotice, title: String, body: String, store: Store, myKey: String) -> CommunicationNotifications.Sender {
        let named = body.range(of: ": ").map { String(body[..<$0.lowerBound]) }
        if notice.chat.isNetChat, let c = store.netChat(notice.chat), !c.isDirect {
            return .init(chat: notice.chat, key: notice.reactor, name: named ?? title, avatar: store.avatar(of: notice.reactor), groupName: c.title,
                         groupAvatar: store.avatar(of: notice.chat), myKey: myKey)
        }
        if let g = store.group(notice.chat) {
            return .init(chat: notice.chat, key: notice.reactor, name: named ?? title, avatar: store.avatar(of: notice.reactor), groupName: g.name,
                         groupAvatar: store.groupImages(notice.chat).avatar, myKey: myKey)
        }
        return .init(chat: notice.chat, key: notice.reactor, name: title, avatar: store.avatar(of: notice.reactor), groupName: nil, groupAvatar: nil,
                     myKey: myKey)
    }

    /// In der App zeigen (AppModel.notify).
    static func post(_ notice: ReactionNotice, title: String, body: String, prefs: NotificationPrefs, store: Store?, myKey: String) async {
        guard let content = content(notice, title: title, body: body, prefs: prefs) else { return }
        let final = store.map { CommunicationNotifications.decorate(content, sender(notice, title: title, body: body, store: $0, myKey: myKey)) } ?? content
        await NotificationContent.add(UNNotificationRequest(identifier: notice.notificationId, content: final, trigger: nil))
    }
}
