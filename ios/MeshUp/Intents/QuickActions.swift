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
        let items = picks.map { c in
            UIApplicationShortcutItem(type: chatType, localizedTitle: c.group?.name ?? c.contact.displayName, localizedSubtitle: nil,
                                      icon: UIApplicationShortcutIcon(systemImageName: c.group != nil ? "person.2" : "person.crop.circle"),
                                      userInfo: ["chat": c.id as NSString])
        }
        let current = UIApplication.shared.shortcutItems ?? []
        if current.map(\.localizedTitle) != items.map(\.localizedTitle) || current.map({ $0.userInfo?["chat"] as? String }) != items.map({ $0.userInfo?["chat"] as? String }) {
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

/// Szenen-Delegat nur für die App-Kurzbefehle, während die App läuft (die Oberfläche selbst baut SwiftUI).
final class QuickActionSceneDelegate: NSObject, UIWindowSceneDelegate {
    func windowScene(_ windowScene: UIWindowScene, performActionFor shortcutItem: UIApplicationShortcutItem,
                     completionHandler: @escaping (Bool) -> Void) {
        completionHandler(QuickActions.perform(shortcutItem))
    }
}
