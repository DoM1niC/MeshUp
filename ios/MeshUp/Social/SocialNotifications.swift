import MeshUpCore
import UIKit
import UserNotifications

/// Benachrichtigungen zu Feed und Community-Einladungen (Notifier.notifyFeed und notifyCommunityInvite der App): Der Kern
/// meldet sie als MessengerEvent.incoming mit einem [SocialNotice] als messageId (Titel und Text fertig). Kommentar, Antwort
/// und Erwähnung tragen „Gefällt mir“ und „Antworten“, Einladungen „Ablehnen“ und „Annehmen“; Antippen öffnet den Beitrag,
/// das Profil bzw. die Leute im Feed oder den Reiter „Communitys“. Die Notification Service Extension füllt dieselben Felder
/// (NotificationService.swift).
@MainActor
enum SocialNotifications {
    nonisolated static let likeAction = "feed.like"
    nonisolated static let replyAction = "feed.reply"
    nonisolated static let acceptAction = "invite.accept"
    nonisolated static let declineAction = "invite.decline"

    /// Kategorien mit Knöpfen – zusätzlich zu der für Nachrichten (AppDelegate).
    nonisolated static var categories: [UNNotificationCategory] {
        let like = UNNotificationAction(identifier: likeAction, title: String(localized: "Gefällt mir"), options: [])
        let reply = UNTextInputNotificationAction(identifier: replyAction, title: String(localized: "Antworten"), options: [],
                                                  textInputButtonTitle: String(localized: "Senden"),
                                                  textInputPlaceholder: String(localized: "Kommentar schreiben …"))
        let decline = UNNotificationAction(identifier: declineAction, title: String(localized: "Ablehnen"), options: [.destructive])
        let accept = UNNotificationAction(identifier: acceptAction, title: String(localized: "Annehmen"), options: [])
        return [
            UNNotificationCategory(identifier: SocialNotice.feedCategory, actions: [like, reply], intentIdentifiers: [], options: []),
            UNNotificationCategory(identifier: SocialNotice.inviteCategory, actions: [decline, accept], intentIdentifiers: [], options: []),
        ]
    }

    /// Hinweis zeigen (aus AppModel.notify, nur mit eingeschalteten Benachrichtigungen); Hinweise derselben Art zum selben Beitrag
    /// ersetzen einander – weitere Reaktionen still (NotificationContent.add). Ohne Inhalt (App-Sperre): ohne Namen, Text und Knöpfe.
    static func post(_ notice: SocialNotice, title: String, body: String, prefs: NotificationPrefs) async {
        let content = UNMutableNotificationContent()
        content.sound = NotificationSounds.sound(notice.kind == .invite ? .invites : .feed)
        content.title = title
        content.body = body
        content.threadIdentifier = notice.chat
        content.categoryIdentifier = notice.category ?? ""
        content.userInfo = [SocialNotice.userInfoKey: notice.messageId]
        if prefs.hideContent { NotificationContent.conceal(content) }
        await NotificationContent.add(UNNotificationRequest(identifier: notice.notificationId, content: content, trigger: nil))
    }

    /// Antippen bzw. Knopf an einer Benachrichtigung (AppDelegate.didReceive); false = kein Hinweis aus Feed bzw. Communitys.
    nonisolated static func handle(_ response: UNNotificationResponse, done: @escaping @Sendable () -> Void) -> Bool {
        guard let raw = response.notification.request.content.userInfo[SocialNotice.userInfoKey] as? String,
              let notice = SocialNotice(messageId: raw) else { return false }
        let action = response.actionIdentifier
        let text = (response as? UNTextInputNotificationResponse)?.userText
        Task { @MainActor in
            await handle(notice, action: action, text: text)
            done()
        }
        return true
    }

    private static func handle(_ notice: SocialNotice, action: String, text: String?) async {
        let app = AppModel.shared
        switch action {
        case likeAction, replyAction, acceptAction, declineAction:
            // Knöpfe laufen im Hintergrund: Kern bei Bedarf laden, danach Wartendes ins Postfach.
            if app.messenger == nil { await app.load() }
            guard let m = app.messenger else { return }
            switch action {
            case likeAction:
                if let item = notice.itemId { await m.likeFromNotice(author: notice.actor, id: item) }
            case replyAction:
                let body = text?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
                if let item = notice.itemId, !body.isEmpty, await !m.answerFromNotice(author: notice.actor, id: item, text: body) {
                    await gone()
                }
            case acceptAction:
                if let id = notice.inviteId { await m.acceptCommunityInvite(id) }
            default:
                if let id = notice.inviteId { await m.declineCommunityInvite(id) }
            }
            _ = await m.depositNow(beforeSleep: UIApplication.shared.applicationState != .active)
        default:
            await app.fetchNow()
            open(notice)
        }
    }

    /// Antippen: Beitrag (bei Kommentaren der Beitrag darüber), Profil bzw. Leute im Feed – oder der Reiter „Communitys“.
    static func open(_ notice: SocialNotice) {
        if notice.kind == .invite {
            CommunityModel.shared.path = []
            StatusModel.shared.tab = .communities
            return
        }
        let feed = FeedModel.shared
        feed.section = .feed
        if let author = notice.postAuthor, let id = notice.postId {
            let post = FeedRef(author: author, id: id)
            feed.jump = FeedJump(post: post, item: notice.itemId.flatMap { $0 == id ? nil : FeedRef(author: notice.actor, id: $0) })
            // Schon offen: stehen lassen, nur rollen.
            if feed.path != [.post(post)] { feed.path = [.post(post)] }
        } else if notice.kind == .request {
            feed.path = [.people]
        } else {
            feed.path = [.person(notice.actor)]
        }
        StatusModel.shared.tab = .status
    }

    /// „Antworten“ ging ins Leere: Den Beitrag gibt es nicht mehr (feed_notif_gone der App), still.
    private static func gone() async {
        let content = UNMutableNotificationContent()
        content.title = String(localized: "Diesen Beitrag gibt es nicht mehr")
        content.threadIdentifier = Messenger.feedEventChat
        try? await UNUserNotificationCenter.current().add(UNNotificationRequest(identifier: "feed:gone", content: content, trigger: nil))
    }

    /// Benachrichtigungen zu Einladungen, die es nicht mehr offen gibt (angenommen, abgelehnt, zurückgezogen, abgelaufen), weg.
    static func removeStaleInvites(open: Set<String>) async {
        let center = UNUserNotificationCenter.current()
        let stale = await center.deliveredNotifications().filter { n in
            guard let raw = n.request.content.userInfo[SocialNotice.userInfoKey] as? String, let notice = SocialNotice(messageId: raw),
                  notice.kind == .invite, let id = notice.inviteId else { return false }
            return !open.contains(id)
        }.map(\.request.identifier)
        if !stale.isEmpty { center.removeDeliveredNotifications(withIdentifiers: stale) }
    }
}
