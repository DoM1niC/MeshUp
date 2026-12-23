import Foundation
import LocalAuthentication
import MeshUpCore
import Observation
import UserNotifications

/// Konto und Daten für die Oberfläche: Datenschutz, gesperrte Chats, Speicher. Lädt nach jeder Änderung im Kern nach (AppModel).
@MainActor
@Observable
final class AccountModel {
    static let shared = AccountModel()

    private(set) var privacy = PrivacySettings()
    private(set) var blocked: [Contact] = []
    /// Gesperrte Chats (Schlüssel) und Geheimcode bzw. „ausblenden“.
    private(set) var locked = Set<String>()
    private(set) var lockState = ChatLockState()
    /// Gesperrte Chats sind entsperrt, bis MeshUp in den Hintergrund geht (wie ChatLockSession der App).
    private(set) var chatsUnlocked = false
    /// Geheimcode in die Suche getippt: „Gesperrte Chats“ ist bis zum Verlassen der App zu sehen.
    private(set) var revealed = false
    /// Aus der Suche heraus die gesperrten Chats öffnen.
    var openLocked = false
    /// „Chat exportieren“ für diesen Chat offen.
    var exporting: String?
    /// Hinweis, wenn das Gerät keine Sperre hat (ohne Face ID bzw. Gerätecode lässt sich nichts sperren).
    var noDeviceLock = false

    private var messenger: Messenger? { AppModel.shared.messenger }

    /// Verzeichnis-Eintrag erneuern (alle 12 Stunden fällig, Discovery/Messenger+Discovery.swift) – höchstens alle 10 Minuten nachsehen.
    private var directoryCheckedAt = Date.distantPast

    func refresh() async {
        guard let m = messenger else { return }
        if Date().timeIntervalSince(directoryCheckedAt) > 600 {
            directoryCheckedAt = Date()
            Task { await m.reconcileDirectory() }
        }
        privacy = await m.privacy
        if LinkPreviews.enabled != privacy.linkPreviews { LinkPreviews.enabled = privacy.linkPreviews }
        blocked = await m.blockedContacts()
        locked = await m.lockedChats()
        lockState = await m.chatLockState
    }

    // ---------------------------------------------------------------- Datenschutz

    func setPrivacy(_ change: (inout PrivacySettings) -> Void) async {
        var p = privacy
        change(&p)
        privacy = p
        await messenger?.setPrivacy(p)
        await refresh()
    }

    func unblock(_ key: String) async {
        await messenger?.unblock(key)
        await AppModel.shared.refresh()
        await refresh()
    }

    /// „zuletzt online …“ im Chatkopf – nur, wer selbst „zuletzt online“ zeigt, sieht es bei anderen (Gegenseitigkeit).
    func lastSeenText(_ contact: Contact?) -> String? {
        guard privacy.canSeeLastSeen, let seen = contact?.lastSeen, seen > 0 else { return nil }
        let date = Date(timeIntervalSince1970: Double(seen) / 1000)
        let calendar = Calendar.current
        let time = date.formatted(date: .omitted, time: .shortened)
        if calendar.isDateInToday(date) { return String(localized: "zuletzt online heute um \(time)") }
        if calendar.isDateInYesterday(date) { return String(localized: "zuletzt online gestern um \(time)") }
        return String(localized: "zuletzt online am \(date.formatted(date: .numeric, time: .omitted))")
    }

    // ---------------------------------------------------------------- Chats sperren

    func isLocked(_ chat: String) -> Bool { locked.contains(chat) }

    /// Eintrag „Gesperrte Chats“ oben in der Chatliste.
    var showsLockedEntry: Bool { !locked.isEmpty && (!lockState.hidden || revealed) }

    /// Sperren nur nach Face ID bzw. Gerätecode; aufheben geht aus der offenen Sitzung heraus ohne weiteres Ausweisen (ChatLockActions
    /// der App). Danach sind die gesperrten Chats offen: Wer aus der Chatinfo sperrt, bleibt im Chat.
    func mayChangeLock(_ on: Bool, reason: String) async -> Bool {
        if on || (!chatsUnlocked && Self.deviceSecure) {
            guard await authenticate(reason) else { return false }
        }
        chatsUnlocked = true
        return true
    }

    func setLocked(_ chat: String, _ on: Bool) async {
        guard await mayChangeLock(on, reason: on ? String(localized: "Chat sperren") : String(localized: "Chat entsperren")) else { return }
        await messenger?.setChatLocked(chat, on)
        await refresh()
    }

    /// Alle gesperrten Chats öffnen (bis MeshUp in den Hintergrund geht).
    @discardableResult
    func unlockChats() async -> Bool {
        if chatsUnlocked { return true }
        // Code auf dem iPhone inzwischen ausgeschaltet: nichts mehr zu prüfen – sonst käme niemand mehr an diese Chats (ChatLockActions.unlock).
        chatsUnlocked = Self.deviceSecure ? await authenticate(String(localized: "Gesperrte Chats öffnen")) : true
        return chatsUnlocked
    }

    /// Inhalte eines gesperrten Chats verlassen die App (Export): immer frisch ausweisen, auch wenn die gesperrten Chats gerade offen
    /// sind (ChatLockActions.confirm).
    func confirmLocked(_ reason: String) async -> Bool {
        guard Self.deviceSecure else { return true }
        guard await authenticate(reason) else { return false }
        chatsUnlocked = true
        return true
    }

    /// Hat das iPhone einen Code?
    private static var deviceSecure: Bool { LAContext().canEvaluatePolicy(.deviceOwnerAuthentication, error: nil) }

    /// „Jetzt sperren“ (Gesperrte Chats, Chats/ChatListTools.swift): die gesperrten Chats gleich wieder zu.
    func lockChatsNow() {
        chatsUnlocked = false
        openLocked = false
    }

    /// Hintergrund: gesperrte Chats wieder zu, ausgeblendete wieder weg.
    func sceneChanged(active: Bool) {
        guard !active else { return }
        chatsUnlocked = false
        revealed = false
        openLocked = false
    }

    /// Eingabe in der Suche der Chatliste: der Geheimcode öffnet die gesperrten Chats.
    func checkSecret(_ text: String) async -> Bool {
        guard lockState.hasCode, !locked.isEmpty, ChatLockCode.normalize(text).count >= ChatLockCode.minLength,
              let m = messenger, await m.matchesChatLockCode(text) else { return false }
        revealed = true
        openLocked = true
        return true
    }

    func setCode(_ code: String) async -> Bool {
        let ok = await messenger?.setChatLockCode(code) ?? false
        await refresh()
        return ok
    }

    func removeCode() async {
        await messenger?.removeChatLockCode()
        await refresh()
    }

    func setHidden(_ hidden: Bool) async {
        await messenger?.setLockedChatsHidden(hidden)
        await refresh()
    }

    /// Benachrichtigung zu einem gesperrten Chat: weder Absender noch Inhalt, keine Direktantwort.
    func protect(_ content: UNMutableNotificationContent, chat: String) {
        guard locked.contains(chat) else { return }
        content.title = "MeshUp"
        content.subtitle = ""
        content.body = String(localized: "Neue Nachricht")
        content.categoryIdentifier = ""
    }

    /// Face ID, Touch ID bzw. Gerätecode; ohne eingerichtete Gerätesperre geht es nicht (Hinweis in der Oberfläche).
    func authenticate(_ reason: String) async -> Bool {
        let context = LAContext()
        var error: NSError?
        guard context.canEvaluatePolicy(.deviceOwnerAuthentication, error: &error) else {
            noDeviceLock = true
            return false
        }
        return (try? await context.evaluatePolicy(.deviceOwnerAuthentication, localizedReason: reason)) ?? false
    }
}
