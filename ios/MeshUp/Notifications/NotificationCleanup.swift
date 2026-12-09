import Foundation
import MeshUpCore
import Observation
import UserNotifications

/// Chat-Benachrichtigungen wegräumen, sobald der Chat gelesen ist (Notifier.cancel…/NotificationRefresh der Android-App) – in der
/// App, über „Als gelesen markieren“ oder auf einem anderen Gerät: Dann meldet der Kern den Chat ohne Ungelesenes. Betroffen
/// sind nur Benachrichtigungen zu Nachrichten (Markierung [marker] in userInfo) – nicht verpasste Anrufe, Notrufe oder
/// Erwähnungen im Status. Dazu das Foto einer Nachricht als Anhang (MeshUpCore NotificationImages).
@MainActor
final class NotificationCleanup {
    static let shared = NotificationCleanup()

    /// Schlüssel und Wert in userInfo, die eine Nachrichten-Benachrichtigung kennzeichnen (App und Notification Service Extension).
    nonisolated static let marker = "kind"
    nonisolated static let message = "message"
    /// Gerade erst gezeigte Benachrichtigungen bleiben – die Chatliste kann der neuen Nachricht noch hinterherhinken.
    static let settle: TimeInterval = 2

    private var started = false
    private var pending: Task<Void, Never>?

    func start() {
        guard !started else { return }
        started = true
        observe()
        schedule()
    }

    private func observe() {
        withObservationTracking {
            _ = AppModel.shared.chats
        } onChange: {
            Task { @MainActor in
                NotificationCleanup.shared.schedule()
                NotificationCleanup.shared.observe()
            }
        }
    }

    private func schedule() {
        pending?.cancel()
        pending = Task {
            try? await Task.sleep(nanoseconds: 1_000_000_000)
            guard !Task.isCancelled else { return }
            await sweep()
        }
    }

    /// Benachrichtigungen aller Chats ohne Ungelesenes entfernen.
    private func sweep() async {
        let read = Set(AppModel.shared.chats.filter { $0.unread == 0 }.map(\.id))
        guard !read.isEmpty else { return }
        let center = UNUserNotificationCenter.current()
        let delivered = await center.deliveredNotifications()
        let cutoff = Date().addingTimeInterval(-NotificationCleanup.settle)
        let ids = delivered.filter { n in
            guard n.date < cutoff, let chat = NotificationCleanup.chat(of: n.request.content) else { return false }
            return read.contains(chat)
        }.map(\.request.identifier)
        if !ids.isEmpty { center.removeDeliveredNotifications(withIdentifiers: ids) }
    }

    /// Chat einer Nachrichten-Benachrichtigung; nil = keine (Anruf, Notruf, Status).
    nonisolated static func chat(of content: UNNotificationContent) -> String? {
        guard content.userInfo[marker] as? String == message, content.userInfo["story"] == nil else { return nil }
        return content.userInfo["chat"] as? String
    }

    /// Alle Benachrichtigungen zu Nachrichten in [chat] sofort entfernen („Als gelesen markieren“).
    static func remove(chat: String) {
        let center = UNUserNotificationCenter.current()
        Task {
            let ids = await center.deliveredNotifications().filter { NotificationCleanup.chat(of: $0.request.content) == chat }.map(\.request.identifier)
            if !ids.isEmpty { center.removeDeliveredNotifications(withIdentifiers: ids) }
        }
    }

    /// Foto der Nachricht als Anhang (verkleinerte, richtig gedrehte Kopie); nil = ohne Bild.
    static func attachment(_ messenger: Messenger, chat: String, messageId: String) async -> UNNotificationAttachment? {
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent("notify", isDirectory: true)
        guard let url = await messenger.notificationImage(chat: chat, messageId: messageId, directory: directory) else { return nil }
        return try? UNNotificationAttachment(identifier: "image", url: url, options: nil)
    }
}
