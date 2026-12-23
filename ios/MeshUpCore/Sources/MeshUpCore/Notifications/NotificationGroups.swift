import Foundation

/// Gruppen der Benachrichtigungen auf iOS (NotificationGroups der App). Android hängt Chats und Reaktionen in eine Gruppe mit
/// stiller Zusammenfassung und musste dafür früher umhängen – das zeigte die verbliebene „weg und wieder da“ bzw. ließ sie erneut
/// klingeln (5e68ed38, d6d61dec). iOS stapelt nach threadIdentifier selbst und kennt keine Zusammenfassung, die Kinder mitnimmt.
/// Was davon bleibt, hier als reine Logik (NotificationGroupsTests), die App führt die Schritte aus:
/// - Jede Art hat ihren festen Stapel ([thread]): je Chat, ohne Inhalt alle zusammen, Erwähnungen im Status, Feed und
///   Einladungen je für sich.
/// - Wegnehmen fasst nur die Weggenommenen an ([plan]) – die übrigen bleiben, wo sie sind, und melden sich nicht neu.
/// - Ersetzen (still ohne Inhalt, [NotificationAction.conceal]) und erneutes Zeigen derselben Sache melden sich nie erneut
///   ([delivery]); neu klingelt nur, was neu ist.
public enum NotificationGroups {
    /// Stapel einer Benachrichtigung; nil = keiner (das System stapelt nach der App).
    public static func thread(_ kind: ShownNotification.Kind, concealed: Bool) -> String? {
        switch kind {
        case .message(let chat, _): return NotificationKeys.messageThread(chat: chat, concealed: concealed)
        // Verpasste Anrufe bleiben am Chat: Wird er gelesen, gehen nur die Nachrichten (Anruf erst mit dem Öffnen).
        case .missedCall(let chat, _): return chat
        // Reaktionen am Chat wie in der App (nie ohne Inhalt: dann gibt es sie nicht).
        case .reaction(let chat, _, _), .locationDeclined(let chat): return chat
        case .storyMention: return NotificationKeys.storyMentionThread
        case .feed: return NotificationKeys.feedThread
        case .invite: return NotificationKeys.inviteThread
        case .wake, .other: return nil
        }
    }

    /// Wie eine Benachrichtigung hinausgeht.
    public enum Delivery: Sendable, Equatable {
        /// Mit Ton und Banner (was das System erlaubt).
        case alert
        /// Ohne Ton, passiv (nur in die Mitteilungszentrale) – ersetzt still.
        case silent
    }

    /// Neu zeigen bzw. ersetzen: [shown] = unter [identifier] ist schon eine zu sehen. Dieselbe Nachricht, derselbe Anruf, dieselbe
    /// Erwähnung meldet sich nicht zweimal (AlertedMessages der App); weitere Reaktionen auf denselben Feed-Beitrag auch nicht.
    /// Andere Feed-Hinweise und Einladungen unter derselben Kennung sind Neues (ein weiterer Kommentar) und melden sich.
    public static func delivery(_ kind: ShownNotification.Kind, identifier: String, shown: Bool) -> Delivery {
        guard shown else { return .alert }
        switch kind {
        case .message, .missedCall, .storyMention, .locationDeclined: return .silent
        // Eine weitere Reaktion im Chat ist Neues (der Kern meldet nur geänderte).
        case .reaction: return .alert
        case .feed: return NotificationKeys.alertsOnce(identifier) ? .silent : .alert
        case .invite, .wake, .other: return .alert
        }
    }

    /// Ein Schritt für die App.
    public enum Step: Sendable, Equatable {
        /// Diese auf einmal wegnehmen.
        case remove([String])
        /// Durch dieselbe ohne Namen und Text ersetzen, in [thread] – immer still ([Delivery.silent]).
        case conceal(identifier: String, thread: String?)
    }

    /// Schritte zu den Entscheidungen der Regeln ([NotificationRules]) für die gezeigten Benachrichtigungen ([identifier], was sie
    /// darstellt, Entscheidung): erst alles Wegzunehmende in einem Zug, dann die Ersetzungen. Was bleibt, kommt nicht vor.
    public static func plan(_ decided: [(identifier: String, kind: ShownNotification.Kind, action: NotificationAction)]) -> [Step] {
        var seen = Set<String>()
        var remove = [String]()
        var conceal = [Step]()
        for d in decided where seen.insert(d.identifier).inserted {
            switch d.action {
            case .keep: break
            case .remove: remove.append(d.identifier)
            case .conceal: conceal.append(.conceal(identifier: d.identifier, thread: thread(d.kind, concealed: true)))
            }
        }
        return (remove.isEmpty ? [] : [.remove(remove)]) + conceal
    }
}
