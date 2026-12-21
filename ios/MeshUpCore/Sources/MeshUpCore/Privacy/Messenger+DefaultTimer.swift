import Foundation

/// Standard-Nachrichtendauer (Datenschutz → Selbstlöschende Nachrichten der App, defaultDisappearingMs): Neue Chats, die man
/// selbst beginnt – Kontakt hinzufügen, „Nachricht schreiben“ an ein Gruppenmitglied, neue Gruppe (auch in einer Community) –,
/// bekommen gleich diese Dauer, wie ChatRepository.applyDefaultTimer der App: mit Hinweis im Chat und an die Gegenseite.
/// Bestehende Chats ändert sie nicht. Gleicht sich mit den eigenen Geräten ab (AccountSync „defaultDisappearingMs“).
public enum DefaultTimer {
    /// Eintrag in der Tabelle settings (ms als Text; fehlt = aus).
    static let setting = "privacy.defaultTimer"

    /// Zur Auswahl wie ChatRepository.TIMER_OPTIONS: aus, 24 Stunden, 7 Tage, 90 Tage.
    public static let options: [Int64] = [0, 24 * 3_600_000, 7 * 24 * 3_600_000, 90 * 24 * 3_600_000]

    /// Höchste Dauer, die ein anderes Gerät setzen darf (IncomingHandler.MAX_TIMER_MS).
    public static let maxMs: Int64 = 90 * 24 * 3_600_000

    /// Außerhalb von 0…[maxMs] gilt „aus“ (wie decode der App, die solche Werte gar nicht annimmt).
    public static func clamp(_ ms: Int64) -> Int64 { (0...maxMs).contains(ms) ? ms : 0 }
}

extension Messenger {
    /// Ist [chat] neu – noch keine Nachricht und nie eine Dauer gesetzt (in der App: keine Unterhaltung)? Vor dem Anlegen fragen.
    func isNewChat(_ chat: String) -> Bool {
        store.messages(chat: chat, limit: 1).isEmpty && store.chatSettings(chat).timerAt == 0
    }

    /// Neuer Chat [chat]: mit der Standard-Nachrichtendauer beginnen, falls eine gesetzt ist (ChatRepository.applyDefaultTimer).
    func applyDefaultTimer(_ chat: String) async {
        let ms = privacy.defaultTimerMs
        guard ms > 0, store.chatSettings(chat).disappearingMs == 0 else { return }
        try? await setTimer(ms, in: chat)
    }
}
