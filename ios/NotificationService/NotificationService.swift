import MeshUpCore
import UserNotifications

/// Notification Service Extension: Ein Weckruf des Mesh-Nodes (APNs, relay/src/apns.js) kommt ohne Inhalt – „Neue Nachricht“.
/// Hier holt MeshUp selbst das Postfach ab (gemeinsame Datenbank und Identität über App Group und Schlüsselbund-Gruppe),
/// verarbeitet es wie die App und zeigt Absender und Text. Ist die App gerade vorn, holt sie selbst ab (der Node hält je Gerät
/// nur eine Steuerverbindung) – dann bleibt der Weckruf, wie er ist, und die App blendet ihn aus.
final class NotificationService: UNNotificationServiceExtension, @unchecked Sendable {
    private let lock = NSLock()
    private var handler: ((UNNotificationContent) -> Void)?
    private var content = UNMutableNotificationContent()
    private var work: Task<Void, Never>?

    override func didReceive(_ request: UNNotificationRequest, withContentHandler contentHandler: @escaping (UNNotificationContent) -> Void) {
        let content = (request.content.mutableCopy() as? UNMutableNotificationContent) ?? UNMutableNotificationContent()
        lock.withLock {
            handler = contentHandler
            self.content = content
        }
        guard content.userInfo["t"] as? String == "wake", !AppGroup.appActive else {
            deliver([])
            return
        }
        // iOS gibt der Erweiterung rund 30 Sekunden; danach serviceExtensionTimeWillExpire.
        work = Task.detached { [self] in
            let found = await NotificationFetch.run(timeout: 22)
            self.deliver(found)
        }
    }

    override func serviceExtensionTimeWillExpire() {
        work?.cancel()
        deliver([])
    }

    /// Genau einmal: die erste neue Nachricht ersetzt den Weckruf, weitere kommen als eigene Benachrichtigungen dazu.
    private func deliver(_ found: [NotificationFetch.Item]) {
        let pending: (((UNNotificationContent) -> Void), UNMutableNotificationContent)? = lock.withLock {
            guard let h = handler else { return nil }
            handler = nil
            return (h, content)
        }
        guard let (handler, content) = pending else { return }
        if let first = found.first {
            NotificationFetch.fill(content, with: first)
            for more in found.dropFirst() {
                let extra = UNMutableNotificationContent()
                extra.sound = .default
                NotificationFetch.fill(extra, with: more)
                UNUserNotificationCenter.current().add(UNNotificationRequest(identifier: "\(more.chat)-\(more.messageId)", content: extra, trigger: nil))
            }
        }
        handler(content)
    }
}

/// Postfach abholen wie die App – mit Kern, Datenbank und Identität aus dem gemeinsamen Bereich.
enum NotificationFetch {
    struct Item: Sendable {
        var chat: String
        var messageId: String
        var sender: String
        var preview: String
    }

    static func run(timeout: TimeInterval) async -> [Item] {
        let defaults = AppGroup.defaults
        var config = MessengerConfiguration(
            databasePath: AppGroup.dataDirectory().appendingPathComponent("meshup.sqlite").path,
            nodes: defaults.stringArray(forKey: "nodes") ?? [MessengerConfiguration.defaultNode],
            lanEnabled: false
        )
        config.background = true
        guard let messenger = try? Messenger.open(secrets: AppGroup.secretStore(), configuration: config), await !messenger.profileName.isEmpty else {
            return []
        }
        let collector = Task {
            var items = [Item]()
            for await event in messenger.events {
                if case .incoming(let chat, let messageId, let sender, let preview) = event {
                    items.append(Item(chat: chat, messageId: messageId, sender: sender, preview: preview))
                }
            }
            return items
        }
        await messenger.fetchOnce(timeout: timeout)
        // Ereignisse, die noch unterwegs sind, abwarten; dann endet die Schleife mit dem Abbruch.
        try? await Task.sleep(nanoseconds: 200_000_000)
        collector.cancel()
        // Gesperrte Chats: weder Absender noch Inhalt (Privacy/ChatLock.swift).
        let locked = await messenger.lockedChats()
        return await collector.value.map { locked.contains($0.chat) ? Item(chat: $0.chat, messageId: $0.messageId, sender: "MeshUp", preview: "") : $0 }
    }

    static func fill(_ content: UNMutableNotificationContent, with item: Item) {
        content.title = item.sender
        content.body = item.preview.isEmpty ? String(localized: "Neue Nachricht") : item.preview
        content.threadIdentifier = item.chat
        content.categoryIdentifier = "message"
        content.userInfo = ["chat": item.chat]
    }
}
