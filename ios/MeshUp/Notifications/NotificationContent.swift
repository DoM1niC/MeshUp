import Foundation
import MeshUpCore
import UserNotifications

/// Benachrichtigungen ohne Namen und Text, stilles Ersetzen und das Anpassen offener an den Stand (MeshUpCore NotificationRules,
/// NotificationGroups) – für die App und die Notification Service Extension, die beide Benachrichtigungen zeigen (project.yml).
enum NotificationContent {
    /// Einstellungen aus der App Group (Benachrichtigungen an/aus, App-Sperre ohne Inhalt).
    static var prefs: NotificationPrefs { NotificationPrefs(defaults: AppGroup.defaults) }

    /// Gerade erst gezeigte bleiben einen Moment (NotificationRules: ShownNotification.settled).
    static let settle: TimeInterval = 2

    /// Ohne Namen und Text (App-Sperre ohne Inhalt, gesperrter Chat): Nachricht „MeshUp – Neue Nachricht“ ohne Bild und Antwort,
    /// Erwähnung im Status ohne Namen, verpasster Anruf ohne Namen und Knöpfe. userInfo muss schon gesetzt sein (die Art steht darin).
    static func conceal(_ content: UNMutableNotificationContent) {
        let shown = ShownNotification(identifier: "", userInfo: content.userInfo)
        switch shown.kind {
        case .storyMention:
            content.title = String(localized: "Du wurdest in einem Status erwähnt")
            content.body = String(localized: "Tippe, um den Status anzusehen")
        case .missedCall:
            // Titel ist der Name, Text „Verpasster Sprachanruf“ – der wird zum Titel (wie in der App: Art oben, „MeshUp“ darunter).
            if !shown.concealed { content.title = content.body }
            content.body = "MeshUp"
        default:
            content.title = "MeshUp"
            content.body = String(localized: "Neue Nachricht")
        }
        content.subtitle = ""
        content.categoryIdentifier = ""
        content.attachments = []
        if let thread = NotificationGroups.thread(shown.kind, concealed: true) { content.threadIdentifier = thread }
        var info = content.userInfo
        info[NotificationKeys.concealedKey] = true
        content.userInfo = info
    }

    /// Still: ohne Ton und ohne Banner, nur in die Mitteilungszentrale.
    static func silence(_ content: UNMutableNotificationContent) {
        content.sound = nil
        content.interruptionLevel = .passive
    }

    /// Zeigen – steht unter der Kennung schon eine und ist es dieselbe Sache, still ersetzen (NotificationGroups.delivery).
    nonisolated(nonsending) static func add(_ request: UNNotificationRequest) async {
        let center = UNUserNotificationCenter.current()
        let shown = await center.deliveredNotifications().contains { $0.request.identifier == request.identifier }
        let kind = ShownNotification(identifier: request.identifier, userInfo: request.content.userInfo).kind
        guard shown, NotificationGroups.delivery(kind, identifier: request.identifier, shown: true) == .silent,
              let content = request.content.mutableCopy() as? UNMutableNotificationContent else {
            try? await center.add(request)
            return
        }
        silence(content)
        try? await center.add(UNNotificationRequest(identifier: request.identifier, content: content, trigger: nil))
    }

    /// Offene Benachrichtigungen dem Stand anpassen: wegnehmen bzw. still ohne Namen und Text ersetzen. [openChat] nur, solange
    /// die App vorn ist; [change]: eben umgestellte Einstellung. Liefert, wann sich von selbst wieder etwas ändert (Ablauf).
    @discardableResult
    static func review(_ messenger: Messenger, openChat: String? = nil, appActive: Bool = false,
                       change: NotificationPrefs.Change? = nil) async -> Date? {
        let center = UNUserNotificationCenter.current()
        let delivered = await center.deliveredNotifications()
        guard !delivered.isEmpty else { return nil }
        let cutoff = Date().addingTimeInterval(-settle)
        let shown = delivered.map { ShownNotification(identifier: $0.request.identifier, userInfo: $0.request.content.userInfo, settled: $0.date < cutoff) }
        let facts = await messenger.notificationFacts(for: shown, openChat: openChat, appActive: appActive)
        let prefs = prefs
        let decided = zip(delivered, shown).map { n, s in
            (identifier: n.request.identifier, kind: s.kind, action: NotificationRules.action(s, facts: facts, prefs: prefs, change: change))
        }
        for step in NotificationGroups.plan(decided) {
            switch step {
            case .remove(let ids):
                center.removeDeliveredNotifications(withIdentifiers: ids)
            case .conceal(let identifier, _):
                guard let old = delivered.first(where: { $0.request.identifier == identifier })?.request.content else { continue }
                // Neu aufgebaut statt kopiert: Eine Mitteilung als Unterhaltung trüge sonst Name und Bild des Absenders weiter.
                let content = UNMutableNotificationContent()
                content.title = old.title
                content.body = old.body
                content.threadIdentifier = old.threadIdentifier
                content.userInfo = old.userInfo
                conceal(content)
                silence(content)
                try? await center.add(UNNotificationRequest(identifier: identifier, content: content, trigger: nil))
            }
        }
        return facts.nextChange.map { Date(timeIntervalSince1970: Double($0) / 1000) }
    }

    /// Bestimmte Benachrichtigungen wegnehmen (Feed-Beitrag bzw. -Profil geöffnet) – über die Kennung oder, wenn die
    /// Notification Service Extension sie unter der eines Weckrufs zeigt, über das, was sie darstellt.
    static func remove(where matches: @escaping @Sendable (String, ShownNotification.Kind) -> Bool) async {
        let center = UNUserNotificationCenter.current()
        let ids = await center.deliveredNotifications().filter { n in
            matches(n.request.identifier, ShownNotification(identifier: n.request.identifier, userInfo: n.request.content.userInfo).kind)
        }.map(\.request.identifier)
        if !ids.isEmpty { center.removeDeliveredNotifications(withIdentifiers: ids) }
    }
}
