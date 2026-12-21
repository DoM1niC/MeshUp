import MeshUpCore
import SwiftUI

/// Einstellungen → Benachrichtigungen → Einzelchats und Gruppenchats (NotificationsPage der App): „Benachrichtigungen bei
/// Reaktionen“ je Art (nur auf diesem Gerät; MeshUpCore ReactionNotifySettings).
struct NotificationCategorySections: View {
    @Environment(AppModel.self) private var model
    @State private var reactions = ReactionNotifySettings()

    var body: some View {
        Group {
            Section("Einzelchats") {
                reactionToggle(\.direct)
                    .accessibilityIdentifier("notifications.reactions.direct")
            }
            Section("Gruppenchats") {
                reactionToggle(\.groups)
                    .accessibilityIdentifier("notifications.reactions.groups")
            }
        }
        .task { reactions = await model.messenger?.reactionNotifySettings ?? ReactionNotifySettings() }
    }

    private func reactionToggle(_ path: WritableKeyPath<ReactionNotifySettings, Bool>) -> some View {
        Toggle(isOn: Binding(get: { reactions[keyPath: path] }, set: { on in
            reactions[keyPath: path] = on
            let wanted = reactions
            Task { await model.messenger?.setReactionNotifySettings(wanted) }
        })) {
            VStack(alignment: .leading, spacing: 2) {
                Text("Benachrichtigungen bei Reaktionen")
                Text("Benachrichtigungen bei Reaktionen auf von dir gesendete Nachrichten anzeigen")
                    .font(.caption)
                    .foregroundStyle(.secondary)
            }
        }
    }
}
