import Foundation
import MeshUpCore
import Observation
import UIKit
import UserNotifications

/// Offene Benachrichtigungen folgen dem Stand (Notifier der App, d6d61dec; Regeln in MeshUpCore NotificationRules): Nach jeder
/// Änderung der Chatliste, der Status, des offenen Chats und der Einstellungen sieht die App nach, was noch gilt –
/// - Nachrichten gehen, sobald sie gelesen, gelöscht oder abgelaufen sind, der Chat offen, weg oder blockiert ist; ein
///   stummgeschalteter Chat (hier oder in einem Netz) behält nur, wo ich erwähnt bin;
/// - Erwähnungen im Status gehen, wenn er angesehen, gelöscht oder abgelaufen ist (zum Ablauf wird eigens nachgesehen);
/// - verpasste Anrufe gehen mit dem Öffnen des Chats und dem Blockieren;
/// - Benachrichtigungen aus bzw. App-Sperre ohne Inhalt: Was Namen und Text zeigt, geht bzw. steht still ohne da.
/// Dazu das Foto einer Nachricht als Anhang (MeshUpCore NotificationImages).
@MainActor
final class NotificationCleanup {
    static let shared = NotificationCleanup()

    /// Schlüssel und Wert in userInfo, die eine Nachrichten-Benachrichtigung kennzeichnen (App und Notification Service Extension).
    nonisolated static let marker = NotificationKeys.kindKey
    nonisolated static let message = NotificationKeys.messageKind
    /// Gerade erst gezeigte Benachrichtigungen bleiben – die Chatliste kann der neuen Nachricht noch hinterherhinken.
    static let settle = NotificationContent.settle

    private var started = false
    private var pending: Task<Void, Never>?
    /// Nachsehen, wenn etwas abläuft (Status, selbstlöschende Nachricht).
    private var timer: Task<Void, Never>?
    /// Zuletzt gesicherte Einstellungen (für den Vergleich beim Umstellen).
    private(set) var prefs = NotificationContent.prefs

    func start() {
        guard !started else { return }
        started = true
        // Mitgelieferte Töne für die Notification Service Extension (Notifications/NotificationSounds.swift).
        NotificationSounds.install()
        // Die App-Sperre steht in den Einstellungen der App – die Erweiterung liest nur die App Group.
        syncAppLock()
        observe()
        observeNow()
        NotificationCenter.default.addObserver(forName: UIApplication.didBecomeActiveNotification, object: nil, queue: .main) { _ in
            Task { @MainActor in NotificationCleanup.shared.schedule(after: 0) }
        }
        schedule()
    }

    /// Chatliste und Status: nach der üblichen Sekunde (es kommt oft mehreres kurz nacheinander).
    private func observe() {
        withObservationTracking {
            _ = AppModel.shared.chats
            _ = StatusModel.shared.stories
        } onChange: {
            Task { @MainActor in
                NotificationCleanup.shared.schedule()
                NotificationCleanup.shared.observe()
            }
        }
    }

    /// Offener Chat (ChatViewModel der App: cancelConversation, cancelMissedCall) und App-Sperre: gleich.
    private func observeNow() {
        withObservationTracking {
            _ = AppModel.shared.openChat
            _ = AppModel.shared.lockSetting
        } onChange: {
            Task { @MainActor in
                NotificationCleanup.shared.syncAppLock()
                NotificationCleanup.shared.schedule(after: 0)
                NotificationCleanup.shared.observeNow()
            }
        }
    }

    private func syncAppLock() {
        let lock = AppModel.shared.lockSetting
        var new = prefs
        new.appLock = lock
        if new != prefs || NotificationPrefs(defaults: AppGroup.defaults) != new { prefsChanged(new) }
    }

    /// Einstellungen geändert (Einstellungen → Benachrichtigungen, App-Sperre): sichern und Gezeigtes gleich anpassen.
    func prefsChanged(_ new: NotificationPrefs) {
        let change = NotificationPrefs.change(from: prefs, to: new)
        prefs = new
        new.save(to: AppGroup.defaults)
        schedule(after: 0, change: change)
    }

    /// Stand eines Chats anderswo geändert (Abgleich eigener Geräte: gelesen bzw. stummgeschaltet, OwnState der App) – gleich
    /// nachsehen. Was als MessengerEvent.changed kommt, merkt die App ohnehin an der Chatliste.
    func chatChanged(_ chat: String) { schedule(after: 0) }

    /// Etwas in einem Chat ist anders (bearbeitet, gelöscht) – auch wenn die Chatliste gleich aussieht.
    func contentChanged() { schedule() }

    /// Höchstens ein Nachsehen wartet; ein früheres ersetzt ein späteres (sonst schöbe jede Änderung es weiter hinaus).
    private func schedule(after seconds: TimeInterval = 1, change: NotificationPrefs.Change? = nil) {
        // Ausschalten wiegt schwerer als Verbergen – es geht nicht verloren, wenn gleich danach etwas anderes nachsehen lässt.
        if let change, pendingChange != .switchedOff { pendingChange = change }
        let due = Date().addingTimeInterval(seconds)
        if pending != nil, let pendingDue, pendingDue <= due { return }
        pending?.cancel()
        pendingDue = due
        pending = Task {
            if seconds > 0 { try? await Task.sleep(nanoseconds: UInt64(seconds * 1_000_000_000)) }
            guard !Task.isCancelled else { return }
            let change = pendingChange
            pendingChange = nil
            pending = nil
            pendingDue = nil
            await review(change: change)
        }
    }

    private var pendingDue: Date?
    private var pendingChange: NotificationPrefs.Change?

    private func review(change: NotificationPrefs.Change?) async {
        guard let m = AppModel.shared.messenger else { return }
        let active = UIApplication.shared.applicationState == .active
        let next = await NotificationContent.review(m, openChat: active ? AppModel.shared.openChat : nil, appActive: active, change: change)
        timer?.cancel()
        guard let next else { return }
        timer = Task {
            try? await Task.sleep(nanoseconds: UInt64(max(next.timeIntervalSinceNow + 1, 1) * 1_000_000_000))
            guard !Task.isCancelled else { return }
            NotificationCleanup.shared.schedule(after: 0)
        }
    }

    /// Chat einer Nachrichten-Benachrichtigung; nil = keine (Anruf, Notruf, Status).
    nonisolated static func chat(of content: UNNotificationContent) -> String? {
        if case .message(let chat, _) = ShownNotification(identifier: "", userInfo: content.userInfo).kind { return chat }
        return nil
    }

    /// Alle Benachrichtigungen zu Nachrichten in [chat] sofort entfernen („Als gelesen markieren“) – auch die Reaktion darin
    /// (cancelConversation der App).
    static func remove(chat: String) {
        Task {
            await NotificationContent.remove { _, kind in
                switch kind {
                case .message(let c, _), .reaction(let c, _, _), .locationDeclined(let c): return c == chat
                default: return false
                }
            }
        }
    }

    /// Chat geleert bzw. gelöscht (onMessagesDeleted der App ohne IDs): seine Nachrichten und ein verpasster Anruf daraus sind
    /// erledigt – nach „Chat leeren“ und „Chat löschen“ (Chats/ChatManage.swift).
    static func chatCleared(_ chat: String) {
        Task {
            await NotificationContent.remove { _, kind in
                switch kind {
                case .message(let c, _), .missedCall(let c, _), .reaction(let c, _, _), .locationDeclined(let c): return c == chat
                default: return false
                }
            }
        }
    }

    /// Beitrag [postId] im Feed geöffnet: Kommentar, Antwort, Reaktion und Erwähnung dazu sind gesehen (cancelFeedPost der App).
    static func feedPostOpened(_ postId: String) {
        let ids = Set(NotificationKeys.feedPost(postId))
        Task { await NotificationContent.remove { identifier, kind in ids.contains(identifier) || ShownNotification(kind: kind).feedIdentifier.map(ids.contains) == true } }
    }

    /// Feed von [key] geöffnet: „folgt dir jetzt“, Folge-Anfrage und „angenommen“ sind gesehen (cancelFeedPerson der App).
    static func feedPersonOpened(_ key: String) {
        let ids = Set(NotificationKeys.feedPerson(key))
        Task { await NotificationContent.remove { identifier, kind in ids.contains(identifier) || ShownNotification(kind: kind).feedIdentifier.map(ids.contains) == true } }
    }

    /// Foto der Nachricht als Anhang (verkleinerte, richtig gedrehte Kopie); nil = ohne Bild.
    static func attachment(_ messenger: Messenger, chat: String, messageId: String) async -> UNNotificationAttachment? {
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent("notify", isDirectory: true)
        guard let url = await messenger.notificationImage(chat: chat, messageId: messageId, directory: directory) else { return nil }
        return try? UNNotificationAttachment(identifier: "image", url: url, options: nil)
    }
}
