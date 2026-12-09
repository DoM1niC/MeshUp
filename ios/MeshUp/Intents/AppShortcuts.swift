import AppIntents
import MeshUpCore
import UIKit

/// Kurzbefehle und Siri: einen Chat öffnen und eine Nachricht senden. Die Chats kommen aus dem Schnappschuss der Widgets
/// (ChatEntity); gesendet wird wie aus der App – ist sie nicht vorn, liegt die Nachricht danach im Postfach des Empfängers.
struct OpenChatIntent: AppIntent {
    static let title: LocalizedStringResource = "Chat öffnen"
    static let description = IntentDescription("Öffnet einen Chat in MeshUp.")
    static let openAppWhenRun = true

    @Parameter(title: "Chat")
    var chat: ChatEntity

    init() {}

    init(chat: ChatEntity) {
        self.chat = chat
    }

    static var parameterSummary: some ParameterSummary {
        Summary("\(\.$chat) öffnen")
    }

    @MainActor
    func perform() async throws -> some IntentResult {
        AppLinks.open(chat: chat.id)
        return .result()
    }
}

struct SendMessageIntent: AppIntent {
    static let title: LocalizedStringResource = "Nachricht senden"
    static let description = IntentDescription("Schickt eine Textnachricht an einen Chat in MeshUp.")

    @Parameter(title: "Chat")
    var chat: ChatEntity

    @Parameter(title: "Nachricht", inputOptions: String.IntentInputOptions(multiline: true))
    var text: String

    init() {}

    static var parameterSummary: some ParameterSummary {
        Summary("\(\.$text) an \(\.$chat) senden")
    }

    @MainActor
    func perform() async throws -> some IntentResult & ProvidesDialog {
        let body = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !body.isEmpty else { throw IntentError.empty }
        let model = AppModel.shared
        if model.messenger == nil { await model.load() }
        guard let m = model.messenger else { throw IntentError.notReady }
        try await m.sendText(body, to: chat.id)
        // Im Hintergrund gestartet: kurz direkt zustellen lassen, dann ins Postfach (wie die Direktantwort).
        let background = UIApplication.shared.applicationState != .active
        if background { try? await Task.sleep(nanoseconds: 2_000_000_000) }
        _ = await m.depositNow(beforeSleep: background)
        return .result(dialog: "Gesendet an \(chat.title).")
    }

    enum IntentError: Error, CustomLocalizedStringResourceConvertible {
        case empty, notReady

        var localizedStringResource: LocalizedStringResource {
            switch self {
            case .empty: return "Die Nachricht ist leer."
            case .notReady: return "MeshUp ist noch nicht eingerichtet."
            }
        }
    }
}

struct MeshUpShortcuts: AppShortcutsProvider {
    static var appShortcuts: [AppShortcut] {
        AppShortcut(intent: SendMessageIntent(),
                    phrases: ["Nachricht mit \(.applicationName) senden", "Schreib mit \(.applicationName) an \(\.$chat)",
                              "\(.applicationName)-Nachricht an \(\.$chat)"],
                    shortTitle: "Nachricht senden", systemImageName: "paperplane")
        AppShortcut(intent: OpenChatIntent(),
                    phrases: ["Öffne \(\.$chat) in \(.applicationName)", "Chat in \(.applicationName) öffnen"],
                    shortTitle: "Chat öffnen", systemImageName: "bubble.left.and.bubble.right")
    }
}
