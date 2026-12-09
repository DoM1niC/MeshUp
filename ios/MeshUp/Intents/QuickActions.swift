import MeshUpCore
import UIKit

/// App-Kurzbefehle am App-Symbol (share/ConversationShortcuts.kt): die letzten Chats mit Nachrichten, neueste zuerst – wie im
/// Launcher-Menü der Android-App, die keine festen Kurzbefehle hat. Nie dabei (ShortcutPicks.eligible): blockierte Kontakte,
/// verlassene Gruppen (Integrations.eligible) und gesperrte Chats. iOS zeigt am App-Symbol nur Systemsymbole, keine Profilbilder.
@MainActor
enum QuickActions {
    static let chatType = "eu.threedns.meshup.ios.chat"
    /// Mehr als vier zeigt iOS am App-Symbol nicht an.
    static let limit = 4

    /// Aus den Chats, die außerhalb der App erscheinen dürfen (Integrations.publish).
    static func update(_ eligible: [ChatSummary]) {
        let locked = AccountModel.shared.locked
        let picks = eligible.filter { $0.last != nil && !locked.contains($0.id) }
            .sorted { ($0.last?.receivedAt ?? 0) > ($1.last?.receivedAt ?? 0) }
            .prefix(limit)
        let chats = picks.map { c in
            UIApplicationShortcutItem(type: chatType, localizedTitle: c.group?.name ?? c.contact.displayName, localizedSubtitle: nil,
                                      icon: UIApplicationShortcutIcon(systemImageName: c.group != nil ? "person.2" : "person.crop.circle"),
                                      userInfo: ["chat": c.id as NSString])
        }
        let current = UIApplication.shared.shortcutItems ?? []
        // „Notruf“ (Calls/SosQuickAction.swift) bleibt vorn; die Chats füllen bis zur Grenze auf.
        let sos = current.filter { $0.type == SosQuickAction.type }
        let items = sos + chats.prefix(max(0, limit - sos.count))
        func signature(_ list: [UIApplicationShortcutItem]) -> [String] {
            list.map { "\($0.type)|\($0.localizedTitle)|\($0.userInfo?["chat"] as? String ?? "")" }
        }
        if signature(current) != signature(items) {
            UIApplication.shared.shortcutItems = items
        }
    }

    /// Gewählter Kurzbefehl: den Chat öffnen (die Chatliste übernimmt, sobald die App bereit ist).
    @discardableResult
    static func perform(_ item: UIApplicationShortcutItem) -> Bool {
        guard item.type == chatType, let chat = item.userInfo?["chat"] as? String, !chat.isEmpty else { return false }
        AppLinks.open(chat: chat)
        return true
    }
}

/// Szenen-Delegat nur für die Kurzbefehle am App-Symbol – „Notruf“ (Calls/SosQuickAction.swift) und die letzten Chats; das
/// Fenster baut weiter SwiftUI. Beim Kaltstart kommt der gewählte Kurzbefehl mit der Szene, sonst über windowScene(_:performActionFor:).
final class QuickActionSceneDelegate: NSObject, UIWindowSceneDelegate {
    @MainActor
    static func perform(_ item: UIApplicationShortcutItem) -> Bool {
        SosQuickAction.perform(item) || QuickActions.perform(item)
    }

    func scene(_ scene: UIScene, willConnectTo session: UISceneSession, options connectionOptions: UIScene.ConnectionOptions) {
        if let item = connectionOptions.shortcutItem { _ = QuickActionSceneDelegate.perform(item) }
    }

    func windowScene(_ windowScene: UIWindowScene, performActionFor shortcutItem: UIApplicationShortcutItem,
                     completionHandler: @escaping (Bool) -> Void) {
        completionHandler(QuickActionSceneDelegate.perform(shortcutItem))
    }
}
