import MeshUpCore
import SwiftUI

/// Links aus Widgets, Kurzbefehlen und dem Teilen-Menü (AppLinkURL): Chat öffnen, „Neuer Chat“, „Status“ und die App selbst.
/// Kopplungslinks einer Bridge (meshup://bridge?…) gehen an die verbundenen Netze.
@MainActor
@Observable
final class AppLinks {
    static let shared = AppLinks()

    /// „Neuer Chat“ aus dem Widget: Kontakt hinzufügen bzw. auswählen.
    var showNewChat = false
    /// „Status“ aus dem Widget: Text-Status schreiben.
    var showNewStatus = false

    /// true = der Link gehörte hierher.
    @discardableResult
    static func handle(_ url: URL) -> Bool {
        guard url.scheme == "meshup" else { return false }
        switch url.host {
        case "chat":
            guard let id = URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems?.first(where: { $0.name == "id" })?.value, !id.isEmpty else {
                return true
            }
            open(chat: id)
            return true
        case "new-chat":
            StatusModel.shared.tab = .chats
            shared.showNewChat = true
            return true
        case "new-status":
            StatusModel.shared.tab = .status
            shared.showNewStatus = true
            return true
        case "open":
            return true
        case "bridge":
            // Kopplungslink einer eigenen Bridge: erst bestätigen (NetRootAdditions).
            NetworksModel.shared.incomingLink = url.absoluteString
            return true
        default:
            return false
        }
    }

    static func open(chat: String) {
        StatusModel.shared.tab = .chats
        AppModel.shared.pendingChat = chat
    }
}

/// Was die App zusätzlich über allem zeigt: Blätter für „Neuer Chat“ und „Status“ aus dem Widget, die Kopplung einer Bridge –
/// und der Start von Widgets, Vorschlägen und Netzen, sobald die App bereit ist.
struct IntegrationRootAdditions: ViewModifier {
    /// Nicht aus der Umgebung: der Modifier hängt außen an der Wurzel, die Umgebung setzt die App erst darunter.
    @State private var model = AppModel.shared
    @State private var links = AppLinks.shared

    func body(content: Content) -> some View {
        content
            .sheet(isPresented: $links.showNewChat) {
                AddContactView { chat in
                    links.showNewChat = false
                    AppLinks.open(chat: chat)
                }
                .environment(model)
            }
            .fullScreenCover(isPresented: $links.showNewStatus) {
                TextStoryComposer().environment(model)
            }
            .modifier(ShareOutFailureAlert())
            .modifier(NetRootAdditions())
            .onChange(of: model.phase, initial: true) { _, phase in
                guard phase == .ready else { return }
                Integrations.shared.start()
                NetworksModel.shared.start()
                NearbyModel.shared.start()
                NotificationCleanup.shared.start()
            }
    }
}

extension View {
    func integrationRoot() -> some View { modifier(IntegrationRootAdditions()) }
}
