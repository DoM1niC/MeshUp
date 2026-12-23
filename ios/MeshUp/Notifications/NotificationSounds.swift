import Foundation
import MeshUpCore
import UserNotifications

/// Ton einer Benachrichtigung nach Art (MeshUpCore NotificationTones) – für die App und die Notification Service Extension
/// (project.yml). Die mitgelieferten Töne liegen im Bundle der App; iOS sucht sie für Benachrichtigungen der Erweiterung im
/// Ordner Library/Sounds der App Group, deshalb kopiert die App sie beim Start dorthin ([install]).
enum NotificationSounds {
    static var tones: NotificationTones { NotificationTones(defaults: AppGroup.defaults) }

    /// nil = kein Ton.
    static func sound(_ category: ToneCategory?) -> UNNotificationSound? {
        guard let category else { return .default }
        let tones = tones
        if tones.tone(category) == NotificationTones.silent { return nil }
        return tones.fileName(category).map { UNNotificationSound(named: UNNotificationSoundName($0)) } ?? .default
    }

    /// Ton zu einem MessengerEvent.incoming: Einzel- bzw. Gruppenchat (auch in anderen Netzen) nach [store].
    static func sound(chat: String, eventId: String, store: Store?) -> UNNotificationSound? {
        sound(NotificationTones.category(chat: chat, eventId: eventId, group: isGroup(chat, store: store)))
    }

    /// Meldet sich die Art dieses Ereignisses (nicht einzeln ausgeschaltet)?
    static func isOn(chat: String, eventId: String, store: Store?) -> Bool {
        tones.isOn(NotificationTones.category(chat: chat, eventId: eventId, group: isGroup(chat, store: store)))
    }

    static func isGroup(_ chat: String, store: Store?) -> Bool {
        guard let store else { return false }
        if chat.isNetChat { return store.netChat(chat).map { !$0.isDirect } ?? false }
        return store.group(chat) != nil
    }

    /// Mitgelieferte Töne in die App Group kopieren (einmal je Ton; ohne App Group bleibt es beim Bundle der App).
    static func install() {
        let fm = FileManager.default
        guard let target = AppGroup.container?.appendingPathComponent("Library/Sounds", isDirectory: true) else { return }
        try? fm.createDirectory(at: target, withIntermediateDirectories: true)
        for name in NotificationTones.messageTones {
            let file = "\(name).\(NotificationTones.fileExtension)"
            let destination = target.appendingPathComponent(file)
            guard !fm.fileExists(atPath: destination.path), let source = Bundle.main.url(forResource: name, withExtension: NotificationTones.fileExtension) else { continue }
            try? fm.copyItem(at: source, to: destination)
        }
    }
}
