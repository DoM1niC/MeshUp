import UIKit

/// „Notruf“ als Schnellaktion am App-Symbol (lange drücken; die Verknüpfung der App): nur, solange die Notruf-Funktion an ist.
/// Öffnet das Blatt zum Auslösen – ausgelöst wird dort wie sonst erst nach 3 Sekunden Halten.
enum SosQuickAction {
    static let type = "eu.threedns.meshup.ios.sos"

    @MainActor
    static func update(enabled: Bool) {
        var items = UIApplication.shared.shortcutItems ?? []
        items.removeAll { $0.type == type }
        if enabled {
            items.insert(UIApplicationShortcutItem(type: type, localizedTitle: String(localized: "Notruf"),
                                                   localizedSubtitle: String(localized: "SOS auslösen"),
                                                   icon: UIApplicationShortcutIcon(systemImageName: "sos"), userInfo: nil), at: 0)
        }
        UIApplication.shared.shortcutItems = items
    }

    /// Schnellaktion ausführen; false = keine von uns.
    @MainActor
    static func perform(_ item: UIApplicationShortcutItem) -> Bool {
        guard item.type == type else { return false }
        SosController.shared.showOwn = true
        return true
    }
}
