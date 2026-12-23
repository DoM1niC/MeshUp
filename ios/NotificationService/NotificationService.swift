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
        // Benachrichtigungen aus (Einstellungen → Benachrichtigungen): Verwerfen kann die Erweiterung den Weckruf nicht – er kommt
        // still und ohne Inhalt, die App räumt ihn beim nächsten Nachsehen weg (MeshUp/Notifications/NotificationContent.swift).
        guard NotificationContent.prefs.enabled else {
            NotificationContent.silence(content)
            return handler(content)
        }
        // Leises („… hat abgelehnt“) ersetzt den Weckruf nur, wenn sonst nichts da ist.
        let tones = NotificationSounds.tones
        let wanted = found.filter { tones.isOn($0.tone) }
        let switchedOff = wanted.isEmpty && !found.isEmpty
        let found = wanted.filter { !$0.quiet } + wanted.filter(\.quiet)
        guard let first = found.first else {
            // Nur Arten, die ausgeschaltet sind: wie bei „Benachrichtigungen aus“.
            if switchedOff { NotificationContent.silence(content) }
            return handler(content)
        }
        content.sound = NotificationSounds.sound(first.tone)
        NotificationFetch.fill(content, with: first)
        for more in found.dropFirst() {
            let extra = UNMutableNotificationContent()
            extra.sound = NotificationSounds.sound(more.tone)
            NotificationFetch.fill(extra, with: more)
            let identifier = SocialNotice(messageId: more.messageId)?.notificationId ?? ReactionNotice(chat: more.chat, eventId: more.messageId)?.notificationId
                ?? LocationDeclinedNotice(chat: more.chat, eventId: more.messageId)?.notificationId ?? "\(more.chat)-\(more.messageId)"
            UNUserNotificationCenter.current().add(UNNotificationRequest(identifier: identifier,
                                                                         content: CommunicationNotifications.decorate(extra, more.person), trigger: nil))
        }
        // Als Mitteilung einer Unterhaltung: Profilbild des Absenders bzw. der Gruppe (Intents/CommunicationNotifications.swift).
        handler(CommunicationNotifications.decorate(content, first.person))
    }
}

/// Postfach abholen wie die App – mit Kern, Datenbank und Identität aus dem gemeinsamen Bereich.
enum NotificationFetch {
    struct Item: Sendable {
        var chat: String
        var messageId: String
        var sender: String
        var preview: String
        var person: CommunicationNotifications.Sender?
        /// Foto der Nachricht (verkleinerte Kopie, MeshUpCore NotificationImages) – nie bei gesperrten Chats.
        var image: URL?
        /// Gesperrter Chat (Privacy/ChatLock.swift) bzw. App-Sperre ohne Inhalt: ohne Absender, Inhalt und Direktantwort.
        var locked = false
        /// Ton nach Art (MeshUp/Notifications/NotificationSounds.swift); nil = der von iOS.
        var tone: ToneCategory?
        /// Knöpfe: Nachricht bzw. offene Bitte um den Live-Standort.
        var category = NotificationKeys.messageCategory
        var quiet: Bool { LocationDeclinedNotice(chat: chat, eventId: messageId) != nil }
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
                    // Hinweise aus Feed und Communitys kommen ohne Person (kein Gespräch), Reaktionen mit dem Reagierenden.
                    let reaction = ReactionNotice(chat: chat, eventId: messageId)
                    let person = SocialNotice(messageId: messageId) != nil || LocationDeclinedNotice(chat: chat, eventId: messageId) != nil ? nil
                        : reaction.map { ReactionNotifications.sender($0, title: sender, body: preview, store: messenger.store, myKey: messenger.myKey) }
                        ?? CommunicationNotifications.sender(chat: chat, messageId: messageId, name: sender, store: messenger.store, myKey: messenger.myKey)
                    let tone = NotificationTones.category(chat: chat, eventId: messageId, group: NotificationSounds.isGroup(chat, store: messenger.store))
                    items.append(Item(chat: chat, messageId: messageId, sender: sender, preview: preview, person: person, tone: tone,
                                      category: messenger.store.notificationCategory(chat: chat, id: messageId)))
                }
            }
            return items
        }
        await messenger.fetchOnce(timeout: timeout)
        // Ereignisse, die noch unterwegs sind, abwarten; dann endet die Schleife mit dem Abbruch.
        try? await Task.sleep(nanoseconds: 200_000_000)
        collector.cancel()
        // Gesperrte Chats: weder Absender noch Inhalt (Privacy/ChatLock.swift) – auch nicht als Person der Mitteilung.
        let locked = await messenger.lockedChats()
        let hidden = NotificationContent.prefs.hideContent
        var items = [Item]()
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent("notify", isDirectory: true)
        for var item in await collector.value {
            // Reaktionen: ohne Inhalt gar nicht (ReactionNotifications), sonst ohne Bild und nicht in die Widgets.
            if ReactionNotice(chat: item.chat, eventId: item.messageId) != nil || item.quiet {
                if !hidden && !locked.contains(item.chat) { items.append(item) }
                continue
            }
            if locked.contains(item.chat) {
                item = Item(chat: item.chat, messageId: item.messageId, sender: "MeshUp", preview: "", person: nil, locked: true, tone: item.tone)
            } else if hidden {
                // Ohne Namen und Text erst in fill – die Widgets nehmen weiter Name und Vorschau.
                item.person = nil
                item.locked = true
            } else if !item.messageId.hasPrefix(storyPrefix) {
                item.image = await messenger.notificationImage(chat: item.chat, messageId: item.messageId, directory: directory)
            }
            items.append(item)
        }
        // Was inzwischen erledigt ist (gelesen, Status abgelaufen …), weg – die App läuft ja nicht (Notifications/NotificationContent.swift).
        await NotificationContent.review(messenger)
        // Widgets nachziehen, solange die App schläft (Intents/WidgetNudge.swift).
        await WidgetNudge.apply(items.filter { !$0.quiet && ReactionNotice(chat: $0.chat, eventId: $0.messageId) == nil }.map { .init(chat: $0.chat, title: $0.sender, preview: $0.preview) },
                                messenger: messenger)
        return items
    }

    /// Erwähnung im Status (StoryRules.envelopeTag): wie in der App – Tippen öffnet den Status, keine Direktantwort.
    static let storyPrefix = "story:"

    static func fill(_ content: UNMutableNotificationContent, with item: Item) {
        content.threadIdentifier = item.chat
        // Feed und Community-Einladungen: Titel und Text fertig vom Kern, Knöpfe und Antippen wie in der App (SocialNotifications).
        if let notice = SocialNotice(messageId: item.messageId) {
            content.title = item.sender
            content.body = item.preview
            content.threadIdentifier = notice.chat
            content.categoryIdentifier = notice.category ?? ""
            content.userInfo = [SocialNotice.userInfoKey: notice.messageId]
            // App-Sperre ohne Inhalt: ohne Namen, Text und Knöpfe (wie AppModel über SocialNotifications.post).
            if item.locked { NotificationContent.conceal(content) }
            return
        }
        if let notice = ReactionNotice(chat: item.chat, eventId: item.messageId),
           let reaction = ReactionNotifications.content(notice, title: item.sender, body: item.preview, prefs: NotificationContent.prefs) {
            content.title = reaction.title
            content.body = reaction.body
            content.threadIdentifier = reaction.threadIdentifier
            content.categoryIdentifier = reaction.categoryIdentifier
            content.userInfo = reaction.userInfo
            return
        }
        if let notice = LocationDeclinedNotice(chat: item.chat, eventId: item.messageId) {
            return NotificationContent.fill(content, notice, title: item.sender, body: item.preview)
        }
        if item.messageId.hasPrefix(storyPrefix) {
            content.title = String(localized: "\(item.sender) hat dich in einem Status erwähnt")
            content.body = String(localized: "Tippe, um den Status anzusehen")
            content.categoryIdentifier = ""
            content.userInfo = ["chat": item.chat, "story": String(item.messageId.dropFirst(storyPrefix.count))]
            content.threadIdentifier = NotificationKeys.storyMentionThread
            if item.locked { NotificationContent.conceal(content) }
            return
        }
        content.title = item.sender
        content.body = item.preview.isEmpty ? String(localized: "Neue Nachricht") : item.preview
        // Gesperrter Chat (ohne Absender): keine Direktantwort, wie in der App (AccountModel.protect).
        content.categoryIdentifier = item.locked ? "" : item.category
        // Markierung: Sobald der Chat gelesen ist, räumt die App die Benachrichtigung weg (Notifications/NotificationCleanup.swift).
        content.userInfo = ["chat": item.chat, "kind": "message", NotificationKeys.messageIdKey: item.messageId]
        if let image = item.image, let attachment = try? UNNotificationAttachment(identifier: "image", url: image, options: nil) {
            content.attachments = [attachment]
        }
        // Ohne Namen und Text wie in der App: eigener Stapel, Markierung für das Aufräumen.
        if item.locked { NotificationContent.conceal(content) }
    }
}
