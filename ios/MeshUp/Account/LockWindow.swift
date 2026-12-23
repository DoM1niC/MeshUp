import MeshUpCore
import SwiftUI
import UIKit

/// App-Sperre, Chat-Sperre und Sichtschutz in einem eigenen Fenster über allem (LockScreen.kt und ChatLockUi.kt der App): Offene
/// Blätter, Fotos in groß und Menüs liegen sonst über der Sperre und wären auch in der App-Übersicht von iOS zu sehen.
@MainActor
final class LockWindow {
    static let shared = LockWindow()

    enum Cover: Equatable {
        /// App nicht im Vordergrund: kein Bild vom Inhalt.
        case privacy
        case app
        case chat
    }

    private var window: UIWindow?
    private var shown: Cover?

    private var scene: UIWindowScene? {
        UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first { $0.session.role == .windowApplication }
    }

    private var main: UIWindow? { scene?.windows.first { $0 !== window && $0.windowLevel == .normal } }

    /// Liegt über der Chat-Ansicht noch etwas (Blatt, Foto in groß)? Sonst genügt der Platzhalter im Chat selbst.
    private var coversSheets: Bool { main?.rootViewController?.presentedViewController != nil }

    func show(_ cover: Cover?) {
        let cover = cover == .chat && !coversSheets ? nil : cover
        guard cover != shown else { return }
        shown = cover
        guard let cover, let scene else {
            window?.isHidden = true
            window = nil
            return
        }
        // Die Tastatur läge über dem Fenster.
        main?.endEditing(true)
        let w = window ?? UIWindow(windowScene: scene)
        w.windowLevel = .alert + 1
        w.overrideUserInterfaceStyle = main?.traitCollection.userInterfaceStyle ?? .unspecified
        let host = UIHostingController(rootView: LockCoverView(cover: cover).tint(MeshTheme.accent))
        host.view.backgroundColor = .clear
        w.rootViewController = host
        w.isHidden = false
        // Gleich zeichnen: iOS macht das Bild für die App-Übersicht kurz danach.
        w.layoutIfNeeded()
        window = w
    }
}

private struct LockCoverView: View {
    let cover: LockWindow.Cover

    var body: some View {
        ZStack {
            switch cover {
            case .privacy:
                Rectangle().fill(.regularMaterial).ignoresSafeArea()
                Image(systemName: "lock.fill").font(.system(size: 44)).foregroundStyle(.secondary).accessibilityHidden(true)
            case .app:
                Rectangle().fill(.regularMaterial).ignoresSafeArea()
                VStack(spacing: 16) {
                    Image(systemName: "lock.fill").font(.system(size: 44)).accessibilityHidden(true)
                    Text("MeshUp ist gesperrt").font(.headline)
                    Button("Entsperren") { Task { await AppModel.shared.unlock() } }.prominentButton()
                }
            case .chat:
                LockedPlaceholder(title: "Dieser Chat ist gesperrt",
                                  text: "Mit Face ID, Touch ID oder Gerätecode öffnest du ihn – und alle anderen gesperrten Chats, bis du MeshUp verlässt.")
                    .ignoresSafeArea()
            }
        }
        .accessibilityAddTraits(.isModal)
    }
}

extension View {
    /// An der Wurzel der App (MeshUpApp.swift).
    func lockWindow() -> some View { modifier(LockWindowRoot()) }
}

private struct LockWindowRoot: ViewModifier {
    @Environment(\.scenePhase) private var phase
    @Environment(AppModel.self) private var model
    @State private var account = AccountModel.shared
    @State private var calls = CallController.shared

    private var cover: LockWindow.Cover? {
        // Anrufe gehen wie bei der Telefon-App auch gesperrt; der Anruf füllt den Bildschirm.
        if calls.presented { return nil }
        if model.locked { return .app }
        let chatLocked = model.openChat.map(account.isLocked) ?? false
        if phase != .active, model.lockSetting || chatLocked { return .privacy }
        return chatLocked && !account.chatsUnlocked ? .chat : nil
    }

    func body(content: Content) -> some View {
        content.onChange(of: cover, initial: true) { _, now in LockWindow.shared.show(now) }
    }
}
