import Foundation

/// Wer sieht, wenn ich gerade online bin (OnlineVisibility in SettingsRepository.kt).
public enum OnlineVisibility: Int, Sendable, CaseIterable {
    case everyone = 0
    /// Dieselben wie bei „Zuletzt online“.
    case sameAsLastSeen = 1
}

/// Datenschutz-Einstellungen des Kontos, die das Protokoll berühren (AppSettings der App, Abschnitt „Datenschutz“): „Zuletzt
/// online“, „online“, Lesebestätigungen und Tipp-Anzeige. Profilbild und Info stehen in Profile/ (privacy.photo, privacy.about).
public struct PrivacySettings: Sendable, Equatable {
    public var lastSeen: ProfileVisibility = .everyone
    public var online: OnlineVisibility = .everyone
    /// Aus: keine „gelesen“, „abgespielt“ und kein „angesehen“ bei Status – und wie bei WhatsApp sieht man sie dann auch selbst nicht.
    public var readReceipts = true
    /// Aus: andere sehen kein „schreibt …“ bzw. „nimmt auf …“.
    public var typingIndicators = true
    /// Wer mich neu in Gruppen aufnehmen darf: alle oder nur gespeicherte Kontakte (groupsAddPolicy, Visibility 0/1).
    public var groupsAdd: ProfileVisibility = .everyone
    /// Anrufe von Unbekannten (nicht gespeichert) klingeln nicht, sie stehen nur in der Anrufliste (silenceUnknownCallers).
    public var silenceUnknownCallers = false
    /// Beim Senden eines Links Titel und Bild der Seite laden (linkPreviews).
    public var linkPreviews = true
    /// Kartenausschnitte (OpenStreetMap) bei Standorten laden (mapPreviews).
    public var mapPreviews = true
    /// Standard-Nachrichtendauer (defaultDisappearingMs): Neue Chats, die man selbst beginnt, starten mit selbstlöschenden
    /// Nachrichten dieser Dauer (ms); 0 = aus (Privacy/Messenger+DefaultTimer.swift).
    public var defaultTimerMs: Int64 = 0

    public init() {}

    /// Wie bei WhatsApp gegenseitig (PresenceText.canSeeLastSeen): Wer seinen „zuletzt online“ niemandem zeigt, sieht ihn bei anderen nicht.
    public var canSeeLastSeen: Bool { lastSeen != .nobody }

    /// Wer nie zeigt, dass er online ist, sieht das bei anderen auch nicht (PresenceText.canSeeOnline).
    public var canSeeOnline: Bool { canSeeLastSeen || online == .everyone }
}

/// Regeln ohne Zustand – wie IncomingHandler.presenceFor der App, prüfbar ohne Messenger.
public enum PrivacyRules {
    /// Presence an [contact] (nil = kein Kontakt): blockiert nie online und ohne „zuletzt online“; „online“ nur, wenn er es
    /// sehen darf, „zuletzt online“ nur nach [PrivacySettings.lastSeen] – und nur, wenn bekannt ([lastActive] > 0).
    public static func presence(for contact: Contact?, settings: PrivacySettings, active: Bool, lastActive: Int64, now: Int64) -> PresenceSignal {
        if contact?.blocked == true { return PresenceSignal(active: false, lastActiveAgoMs: nil) }
        let lastSeen = ProfileRules.visible(to: contact, settings.lastSeen)
        let online = lastSeen || settings.online == .everyone
        let ago: Int64?
        if !lastSeen || lastActive <= 0 {
            ago = nil
        } else if active {
            ago = 0
        } else {
            ago = max(0, now - lastActive)
        }
        return PresenceSignal(active: active && online, lastActiveAgoMs: ago)
    }

    /// Bestätigungen, die mit [PrivacySettings.readReceipts] = aus nicht hinausgehen: „gelesen“, „abgespielt/geöffnet“ und das
    /// bloße Ansehen eines Status (ein Like geht weiter – eine bewusste Geste, wie in StoryRepository.setLiked).
    static func isReceipt(_ payload: Payload) -> Bool {
        switch payload {
        case .readReceipt: return true
        case .media(.opened): return true
        case .status(.storyView(_, _, let liked)): return liked == nil
        default: return false
        }
    }
}

/// Ein Versiegeln, das der Datenschutz unterdrückt (Lesebestätigungen aus) – die Aufrufer überspringen es wie jeden Fehler.
struct SuppressedByPrivacy: Error {}
