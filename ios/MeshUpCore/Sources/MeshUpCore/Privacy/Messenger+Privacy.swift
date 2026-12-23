import Foundation

/// Datenschutz (Einstellungen → Datenschutz der App): „Zuletzt online“ und „online“, Lesebestätigungen, Tipp-Anzeige,
/// blockierte Kontakte. Gespeichert in der Tabelle settings (privacy.*), wie Profilbild und Info.
extension Messenger {
    public var privacy: PrivacySettings {
        var p = PrivacySettings()
        p.lastSeen = store.setting("privacy.lastSeen").flatMap { Int($0) }.flatMap(ProfileVisibility.init) ?? .everyone
        p.online = store.setting("privacy.online").flatMap { Int($0) }.flatMap(OnlineVisibility.init) ?? .everyone
        p.readReceipts = store.setting("privacy.readReceipts") != "0"
        p.typingIndicators = store.setting("privacy.typing") != "0"
        p.groupsAdd = store.setting("privacy.groupsAdd") == "1" ? .contacts : .everyone
        p.silenceUnknownCallers = store.setting("privacy.silenceUnknown") == "1"
        p.linkPreviews = store.setting("privacy.linkPreviews") != "0"
        p.mapPreviews = store.setting("privacy.mapPreviews") != "0"
        p.defaultTimerMs = DefaultTimer.clamp(Int64(store.setting(DefaultTimer.setting) ?? "") ?? 0)
        return p
    }

    /// Ändern; verbundene Geräte sehen „online“ bzw. „zuletzt online“ sofort neu (wie AppContainer: broadcastPresence).
    public func setPrivacy(_ p: PrivacySettings) async {
        let old = privacy
        guard p != old else { return }
        store.setSetting("privacy.lastSeen", String(p.lastSeen.rawValue))
        store.setSetting("privacy.online", String(p.online.rawValue))
        store.setSetting("privacy.readReceipts", p.readReceipts ? nil : "0")
        store.setSetting("privacy.typing", p.typingIndicators ? nil : "0")
        store.setSetting("privacy.groupsAdd", p.groupsAdd == .everyone ? nil : "1")
        store.setSetting("privacy.silenceUnknown", p.silenceUnknownCallers ? "1" : nil)
        store.setSetting("privacy.linkPreviews", p.linkPreviews ? nil : "0")
        store.setSetting("privacy.mapPreviews", p.mapPreviews ? nil : "0")
        let timer = DefaultTimer.clamp(p.defaultTimerMs)
        store.setSetting(DefaultTimer.setting, timer > 0 ? String(timer) : nil)
        syncChangedSettings() // Abgleich eigener Geräte (Devices/Messenger+OwnSyncSend.swift)
        if p.lastSeen != old.lastSeen || p.online != old.online { await engine.broadcastPresence() }
        if p.canSeeOnline != old.canSeeOnline { await netPresenceAllowedChanged() } // Netze (Networks/Messenger+NetMembers.swift)
        emit(.changed(chat: nil))
    }

    /// Zuletzt aktiv (App vorn) in ms – 0 = unbekannt.
    var lastActive: Int64 { Int64(store.setting("privacy.lastActive") ?? "") ?? 0 }

    /// Die App geht in den Hintergrund bzw. ist vorn: „zuletzt online“ ist jetzt.
    func noteActive() {
        store.setSetting("privacy.lastActive", String(Store.now()))
    }

    /// Presence an [key] nach Datenschutz (IncomingHandler.presenceFor).
    func privacyPresence(for key: String) -> PresenceSignal {
        if foreground { noteActive() }
        return PrivacyRules.presence(for: store.contact(store.accountOf(key)), settings: privacy, active: foreground, lastActive: lastActive, now: Store.now())
    }

    /// Vor dem Versiegeln: Bestätigungen gehen mit „Lesebestätigungen aus“ nicht hinaus (ChatRepository.markRead, sendOpened,
    /// StoryRepository.markViewed). Wirft, damit die Aufrufer (alle mit try?) den Umschlag überspringen.
    func checkPrivacy(_ payload: Payload) throws {
        if !privacy.readReceipts && PrivacyRules.isReceipt(payload) { throw SuppressedByPrivacy() }
    }

    /// Eingehende Bestätigungen: Wer selbst keine sendet, sieht auch keine (IncomingHandler.onReadReceipt, onOpened).
    var acceptsReceipts: Bool { privacy.readReceipts }

    /// Tipp-Anzeige an das Gegenüber – nur, wenn eingeschaltet.
    var sendsTyping: Bool { privacy.typingIndicators }

    /// Darf [sender] mich neu in eine Gruppe aufnehmen? (IncomingHandler.mayAddToGroup: alle bzw. nur gespeicherte Kontakte)
    func mayAddToGroup(_ sender: String) -> Bool {
        privacy.groupsAdd == .everyone || store.contact(store.accountOf(sender))?.saved == true
    }

    /// Anruf von [key] stumm: „Unbekannte Anrufer stummschalten“ und nicht gespeichert (CallManager der App).
    func callSilenced(_ key: String) -> Bool {
        privacy.silenceUnknownCallers && store.contact(store.accountOf(key))?.saved != true
    }

    // ---------------------------------------------------------------- Blockierte Kontakte

    /// Blockierte Kontakte, nach Name (Einstellungen → Datenschutz → Blockierte Kontakte).
    public func blockedContacts() -> [Contact] {
        store.contacts().filter(\.blocked).sorted { $0.displayName.localizedCaseInsensitiveCompare($1.displayName) == .orderedAscending }
    }

    /// Freigeben: wieder verbinden, Profil und Status wie vorher (Kontakt bleibt ungespeichert, wie in der App).
    public func unblock(_ key: String) async {
        await setBlocked(key, false)
    }
}
