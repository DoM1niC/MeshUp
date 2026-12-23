import MeshUpCore
import SwiftUI

/// MeshUp für iOS: eigenständiger Client mit eigener Identität, der das MeshUp-Protokoll spricht (MeshUpCore) und mit der
/// Android-App interoperiert – Einzelchats mit Text über Mesh-Node, Postfach und WLAN.
@main
struct MeshUpApp: App {
    @UIApplicationDelegateAdaptor(AppDelegate.self) private var delegate
    @State private var model = AppModel.shared
    @Environment(\.scenePhase) private var scenePhase

    var body: some Scene {
        WindowGroup {
            RootView()
                .privacyCover()
                .environment(model)
                .integrationRoot()
                .moveRoot()
                .pairRoot()
                .handoverRoot()
                .appearanceRoot()
                .task { await model.load() }
                .onOpenURL { url in
                    if AppLinks.handle(url) { return }
                    if MoveModel.handle(url) { return }
                    if PairModel.handle(url) { return }
                    if let card = model.card(from: url.absoluteString) { model.incomingCard = card }
                    else if let invite = model.groupInvite(from: url.absoluteString) { model.groups.incomingInvite = invite }
                    else if let link = CommunityLink.find(url.absoluteString) { CommunityModel.shared.open(link) }
                }
        }
        .onChange(of: scenePhase) { _, phase in
            switch phase {
            case .active: Task { await model.scenePhaseChanged(active: true) }
            case .background:
                AppDelegate.schedule()
                Task { await model.scenePhaseChanged(active: false) }
            default: break
            }
        }
    }
}

struct RootView: View {
    @Environment(AppModel.self) private var model
    @State private var status = StatusModel.shared

    var body: some View {
        switch model.phase {
        case .loading:
            ProgressView()
        case .onboarding:
            OnboardingView()
        case .ready:
            // Unten die Reiter wie in der App: Chats, Aktuelles (Status, Feed) und Communitys. Der Statusbetrachter liegt darüber (aus Liste, Chat, Kontaktinfo).
            TabView(selection: $status.tab) {
                ChatListView()
                    .tabItem { Label("Chats", systemImage: "bubble.left.and.bubble.right") }
                    .badge(model.unreadChatCount)
                    .tag(StatusModel.AppTab.chats)
                // „Aktuelles“ wie in der App: Status und Feed (Views/Social/FeedViews.swift).
                UpdatesView()
                    .tabItem { Label("Aktuelles", systemImage: "circle.dashed") }
                    .badge(FeedModel.shared.newCount)
                    .tag(StatusModel.AppTab.status)
                // „Communitys“ wie in der App (Views/Social/CommunityViews.swift), Zahl = offene Einladungen.
                CommunitiesView()
                    .tabItem { Label("Communitys", systemImage: "person.3.sequence") }
                    .badge(CommunityModel.shared.openInvites)
                    .tag(StatusModel.AppTab.communities)
                CallLogView()
                    .tabItem { Label("Anrufe", systemImage: "phone") }
                    .badge(CallController.shared.unseenMissed)
                    .tag(StatusModel.AppTab.calls)
                // „In der Nähe“ wie in der App (Nearby/NearbyView.swift), Zahl = direkt verbundene Konten.
                NearbyView()
                    .tabItem { Label("In der Nähe", systemImage: "point.3.connected.trianglepath.dotted") }
                    .badge(NearbyModel.shared.peers.count)
                    .tag(StatusModel.AppTab.nearby)
            }
            .callAccessory()
            .callScreen()
            .fullScreenCover(item: $status.viewer) { target in
                StoryViewerView(target: target)
                    .environment(model)
            }
            .onChange(of: model.pendingChat) { _, chat in
                if chat != nil { status.tab = .chats }
            }
            .onChange(of: model.locked) { _, locked in
                if locked { status.viewer = nil }
            }
            .overlay {
                if model.locked {
                    ZStack {
                        Rectangle().fill(.ultraThinMaterial).ignoresSafeArea()
                        VStack(spacing: 16) {
                            Image(systemName: "lock.fill").font(.system(size: 44))
                            Text("MeshUp ist gesperrt").font(.headline)
                            Button("Entsperren") { Task { await model.unlock() } }.prominentButton()
                        }
                    }
                }
            }
        case .failed(let message):
            ContentUnavailableView {
                Label("MeshUp konnte nicht starten", systemImage: "exclamationmark.triangle")
            } description: {
                Text(message)
            }
        }
    }
}
