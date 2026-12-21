import Foundation

/// Töne je Art der Benachrichtigung (Kanäle der App: Einzelchats, Gruppenchats, Reaktionen, Anrufe). Android lässt jeden Ton des
/// Telefons wählen; iOS spielt für Benachrichtigungen und CallKit nur Töne, die die App selbst mitbringt – deshalb eine feste
/// Auswahl mitgelieferter Töne (MeshUp/Resources/Sounds), dazu „Standard“ (der Ton von iOS) und – außer bei Anrufen – „Kein Ton“.
/// Gespeichert in der App Group, damit die Notification Service Extension denselben Ton nimmt. Nur auf diesem Gerät.
public enum ToneCategory: String, CaseIterable, Sendable {
    case direct, groups, reactions, calls
}

public struct NotificationTones: Sendable, Equatable {
    /// „Standard“: der Ton von iOS (bei Anrufen der Klingelton von iOS).
    public static let standard = ""
    /// „Kein Ton“ (nicht für Anrufe: CallKit klingelt immer).
    public static let silent = "none"
    /// Mitgelieferte Töne (Dateiname ohne „.caf“).
    public static let messageTones = ["tone-glocke", "tone-pling", "tone-tropfen", "tone-akkord", "tone-zweiklang"]
    public static let ringtones = ["ring-marimba", "ring-klassisch", "ring-glocken"]
    public static let fileExtension = "caf"

    /// Zur Auswahl je Art, in dieser Reihenfolge.
    public static func options(_ category: ToneCategory) -> [String] {
        category == .calls ? [standard] + ringtones : [standard, silent] + messageTones
    }

    private var chosen: [ToneCategory: String] = [:]

    public init() {}

    static func key(_ c: ToneCategory) -> String { "tone.\(c.rawValue)" }

    public init(defaults: UserDefaults) {
        for c in ToneCategory.allCases {
            if let v = defaults.string(forKey: Self.key(c)) { set(c, v) }
        }
    }

    public func save(to defaults: UserDefaults) {
        for c in ToneCategory.allCases {
            let v = tone(c)
            if v == Self.standard { defaults.removeObject(forKey: Self.key(c)) } else { defaults.set(v, forKey: Self.key(c)) }
        }
    }

    /// Gewählter Ton: [standard], [silent] oder ein Dateiname.
    public func tone(_ c: ToneCategory) -> String { chosen[c] ?? Self.standard }

    /// Unbekanntes (etwa ein Ton, den eine neuere Version mitbrachte) gilt als „Standard“.
    public mutating func set(_ c: ToneCategory, _ tone: String) {
        chosen[c] = Self.options(c).contains(tone) && tone != Self.standard ? tone : nil
    }

    /// Dateiname des Tons ([fileExtension]) bzw. nil für „Standard“ und „Kein Ton“.
    public func fileName(_ c: ToneCategory) -> String? {
        let t = tone(c)
        return t == Self.standard || t == Self.silent ? nil : "\(t).\(Self.fileExtension)"
    }

    /// Welcher Ton zu einem MessengerEvent.incoming gehört: Reaktionen ihre, Nachrichten nach Einzel- bzw. Gruppenchat ([group]);
    /// Feed, Communitys und Status-Erwähnungen behalten den Ton von iOS (nil).
    public static func category(chat: String, eventId: String, group: Bool) -> ToneCategory? {
        if SocialNotice(messageId: eventId) != nil || eventId.hasPrefix(StoryRules.tagPrefix) { return nil }
        if ReactionNotice(chat: chat, eventId: eventId) != nil { return .reactions }
        return group ? .groups : .direct
    }
}
